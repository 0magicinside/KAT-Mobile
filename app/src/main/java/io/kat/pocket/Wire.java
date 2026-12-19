package io.kat.pocket;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Original bounded protobuf framing and KAT Link v1 codec. No companion app source reused. */
public final class Wire {
    public static byte[] varint(long v) {
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        do {int b=(int)(v&127);v>>>=7;o.write(b|(v!=0?128:0));}while(v!=0);
        return o.toByteArray();
    }
    public static byte[] cat(byte[]... chunks) {
        ByteArrayOutputStream o=new ByteArrayOutputStream();for(byte[] b:chunks)o.write(b,0,b.length);return o.toByteArray();
    }
    public static byte[] num(int field,long value) {return cat(varint((long)field<<3),varint(value));}
    public static byte[] bytes(int field,byte[] value) {return cat(varint(((long)field<<3)|2),varint(value.length),value);}
    public static byte[] str(int field,String value) {return bytes(field,value.getBytes(StandardCharsets.UTF_8));}
    public static byte[] frame(int id,int kind,byte[] payload) {
        return frame(id,kind,payload,false);
    }
    public static byte[] frame(int id,int kind,byte[] payload,boolean hasNext) {
        byte[] body=cat(num(1,id),hasNext?num(3,1):new byte[0],bytes(kind,payload));return cat(varint(body.length),body);
    }
    public static Map<Integer,Object> fields(byte[] b) {
        Reader r=new Reader(b);Map<Integer,Object> out=new HashMap<>();
        while(r.left()>0) {
            long tag=r.vint();int kind=(int)tag&7,id=(int)(tag>>>3);
            if(id==0)throw new IllegalArgumentException("Invalid protobuf field");
            if(kind==0)out.put(id,r.vint());
            else if(kind==2){long n=r.vint();if(n>8192)throw new IllegalArgumentException("Frame too large");out.put(id,r.take((int)n));}
            else if(kind==1)r.take(8);else if(kind==5)r.take(4);
            else throw new IllegalArgumentException("Unsupported wire encoding");
        }
        return out;
    }
    public static long number(Map<Integer,Object> f,int id) {Object v=f.get(id);return v instanceof Long?(Long)v:0;}
    public static byte[] data(Map<Integer,Object> f,int id) {Object v=f.get(id);return v instanceof byte[]?(byte[])v:new byte[0];}
    public static byte[] le(long v) {return new byte[]{(byte)v,(byte)(v>>8),(byte)(v>>16),(byte)(v>>24)};}
    public static byte[] utf(String s) {return s.getBytes(StandardCharsets.UTF_8);}
    public static class Reader {
        private final byte[] b;private int p;
        public Reader(byte[] b){this.b=b;}
        public int left(){return b.length-p;}
        public int u8(){if(left()<1)throw new IllegalArgumentException("Short packet");return b[p++]&255;}
        public int i8(){return (byte)u8();}
        public long u32(){return (long)u8()|((long)u8()<<8)|((long)u8()<<16)|((long)u8()<<24);}
        public int i32(){return (int)u32();}
        public long u64(){return u32()|(u32()<<32);}
        public long vint(){long v=0;for(int shift=0;shift<64;shift+=7){int c=u8();v|=(long)(c&127)<<shift;if((c&128)==0)return v;}throw new IllegalArgumentException("Varint overflow");}
        public byte[] take(int n){if(n<0||n>left())throw new IllegalArgumentException("Short packet");byte[] r=Arrays.copyOfRange(b,p,p+n);p+=n;return r;}
        public String string(){return new String(take(u8()),StandardCharsets.UTF_8);}
        public byte[] rest(){return take(left());}
    }
    public static class Frames {
        private byte[] pending=new byte[0];
        public synchronized List<byte[]> feed(byte[] b) {
            pending=cat(pending,b);if(pending.length>16384)throw new IllegalArgumentException("Input buffer exceeded");
            List<byte[]> frames=new ArrayList<>();int start=0;
            while(start<pending.length) {
                int pos=start,length=0,shift=0;boolean complete=false;
                while(pos<pending.length) {
                    int c=pending[pos++]&255;if(shift>=21)throw new IllegalArgumentException("Invalid frame prefix");
                    length|=(c&127)<<shift;shift+=7;
                    if((c&128)==0){complete=true;break;}
                }
                if(!complete)break;
                if(length<1||length>8192)throw new IllegalArgumentException("Invalid frame length");
                if(pending.length-pos<length)break;
                frames.add(Arrays.copyOfRange(pending,pos,pos+length));start=pos+length;
            }
            pending=Arrays.copyOfRange(pending,start,pending.length);return frames;
        }
    }
}
