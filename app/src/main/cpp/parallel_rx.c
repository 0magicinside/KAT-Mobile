// HackRF CS8, 8 MS/s -> 2 or 3 independent CS16 streams at 500 kS/s.
// The caller owns the direct buffer. Each session keeps its own FIR delay and phase.
#include <jni.h>
#include <stdint.h>
#include <string.h>
#include <math.h>
#ifdef __aarch64__
#include <arm_neon.h>
#endif
#define N 160
#define D 16
#define BLOCK 131072
#define TABLE 8192
_Static_assert((TABLE&(TABLE-1))==0,"TABLE must be a power of two: the phase index is masked with TABLE-1");
#define API(x) Java_app_katmobile_ParallelFir_##x

typedef struct {
    int16_t coeff[3][2][N], i[BLOCK+N], q[BLOCK+N], output[2*BLOCK/D];
    int8_t input[2*BLOCK];
    float cosTable[TABLE];
    int phase[3], step[3], count;
} Bank;

static Bank *bank(JNIEnv *env, jobject buffer){
    if ((*env)->GetDirectBufferCapacity(env,buffer) < (jlong)sizeof(Bank)) return NULL;
    return (*env)->GetDirectBufferAddress(env,buffer);
}
JNIEXPORT jint JNICALL API(storage)(JNIEnv *e,jobject o){ return sizeof(Bank); }

JNIEXPORT jboolean JNICALL API(setup)(JNIEnv *e,jobject o,jobject memory,jintArray offsets){
    Bank *b=bank(e,memory);
    int count=(*e)->GetArrayLength(e,offsets);
    if(!b || count<2 || count>3) return JNI_FALSE;
    memset(b,0,sizeof(*b));
    jint hz[3];
    (*e)->GetIntArrayRegion(e,offsets,0,count,hz);
    double h[N],total=0;
    for(int k=0;k<N;k++){
        double x=k-(N-1)*0.5, a=2*M_PI*k/(N-1);
        total+=h[k]=sin(2*M_PI*135000*x/8000000)/(M_PI*x)*(.42-.5*cos(a)+.08*cos(2*a));
    }
    for(int k=0;k<TABLE;k++) b->cosTable[k]=cos(2*M_PI*k/TABLE);
    for(int c=0;c<count;c++){
        if(hz[c]<-1400000 || hz[c]>1400000) return JNI_FALSE;
        // Fold the mixer into the filter. Move the wanted carrier to +125 kHz
        // so the receive core's DC tracker does not suppress it.
        b->step[c]=(125000-hz[c]+1500000)%500000;
        for(int k=0;k<N;k++){
            double arg=-2*M_PI*hz[c]*(k-N+D)/8000000, scale=h[k]*32768/total;
            b->coeff[c][0][k]=lrint(scale*cos(arg));
            b->coeff[c][1][k]=lrint(scale*sin(arg));
        }
    }
    b->count=count;
    return JNI_TRUE;
}

static inline int16_t sat(int v){return v>32767?32767:v< -32768?-32768:v;}
JNIEXPORT jint JNICALL API(process)(JNIEnv *e,jobject o,jobject memory,jbyteArray raw,jint length,jobjectArray channels){
    Bank *b=bank(e,memory);
    int count=(*e)->GetArrayLength(e,channels);
    if(!b || count<2 || count>3 || count!=b->count || length<=0 || length>2*BLOCK ||
       length%(2*D) || length>(*e)->GetArrayLength(e,raw)) return -1;
    int m=length/2,clips=0;
    (*e)->GetByteArrayRegion(e,raw,0,length,b->input);
    for(int j=0;j<m;j++){
        b->i[N-D+j]=b->input[2*j]; b->q[N-D+j]=b->input[2*j+1];
    }
    for(int c=0;c<count;c++){
        const int16_t *re=b->coeff[c][0], *im=b->coeff[c][1];
        int phase=b->phase[c];
        for(int j=0;j<m;j+=D){
            const int16_t *ip=b->i+j,*qp=b->q+j;
#ifdef __aarch64__
            int32x4_t a=vdupq_n_s32(0),z=a,p=a,q=a;
            for(int k=0;k<N;k+=8){
                int16x8_t i=vld1q_s16(ip+k),u=vld1q_s16(qp+k);
                int16x8_t r=vld1q_s16(re+k),s=vld1q_s16(im+k);
                a=vmlal_s16(a,vget_low_s16(i),vget_low_s16(r));
                a=vmlsl_s16(a,vget_low_s16(u),vget_low_s16(s));
                z=vmlal_s16(z,vget_low_s16(i),vget_low_s16(s));
                z=vmlal_s16(z,vget_low_s16(u),vget_low_s16(r));
                p=vmlal_high_s16(p,i,r); p=vmlsl_high_s16(p,u,s);
                q=vmlal_high_s16(q,i,s); q=vmlal_high_s16(q,u,r);
            }
            int x=vaddvq_s32(vaddq_s32(a,p)), y=vaddvq_s32(vaddq_s32(z,q));
#else
            int x=0,y=0;
            for(int k=0;k<N;k++){
                x+=ip[k]*re[k]-qp[k]*im[k];
                y+=ip[k]*im[k]+qp[k]*re[k];
            }
#endif
            // TABLE is a power of two: the mask keeps the read in bounds even if the phase restored
            // from the (Java-writable) state buffer were corrupt; for a valid phase it changes nothing.
            // The product fits 32 bits (499999*8192 < 2^32), and 32-bit phones divide 64 bits slowly.
            int index=(int)((uint32_t)phase*TABLE/500000u)&(TABLE-1);
            float cs=b->cosTable[index],sn=b->cosTable[(index+3*TABLE/4)&(TABLE-1)];
            int r=lrintf((x*cs-y*sn)/128),s=lrintf((x*sn+y*cs)/128);
            clips+=(r!=sat(r)||s!=sat(s));
            b->output[2*(j/D)]=sat(r); b->output[2*(j/D)+1]=sat(s);
            phase+=b->step[c]; if(phase>=500000)phase-=500000;
        }
        b->phase[c]=phase;
        jbyteArray target=(*e)->GetObjectArrayElement(e,channels,c);
        if(!target||(*e)->GetArrayLength(e,target)<2*length/D)return -1;
        (*e)->SetByteArrayRegion(e,target,0,2*length/D,(int8_t*)b->output);
        (*e)->DeleteLocalRef(e,target);
    }
    memmove(b->i,b->i+m,(N-D)*sizeof(int16_t));
    memmove(b->q,b->q+m,(N-D)*sizeof(int16_t));
    return clips;
}
