package io.kat.pocket;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class RpcPipe {
    public interface Transport {void send(byte[] b)throws Exception;}
    public final Transport transport;
    public Runnable onRemoteExit=()->{};
    private final AtomicInteger sequence=new AtomicInteger(1);
    private final Map<Integer,CompletableFuture<Integer>> acks=new ConcurrentHashMap<>();
    private final Map<Integer,CompletableFuture<byte[]>> responses=new ConcurrentHashMap<>();
    private final Wire.Frames frames=new Wire.Frames();
    public RpcPipe(Transport t){transport=t;}
    private final Map<Integer,BlockingQueue<byte[]>> storageReads=new ConcurrentHashMap<>();
    /** Stream a standard storage reply in bounded chunks, including repeated directory entries. */
    public void storage(int request,int response,String path,java.util.function.Consumer<byte[]> file) throws Exception {
        int id=sequence.incrementAndGet();
        BlockingQueue<byte[]> chunks=new ArrayBlockingQueue<>(2048);
        storageReads.put(id,chunks);
        int bytes=0;
        try {
            transport.send(Wire.frame(id,request,Wire.str(1,path)));
            for(;;) {
                byte[] body=chunks.poll(8,TimeUnit.SECONDS);
                if(body==null || body.length==0) throw new IllegalStateException("File transfer interrupted. Exit Remote on the Flipper and retry.");
                bytes+=body.length;
                if(bytes>4*1024*1024) throw new IllegalArgumentException("File or directory exceeds the preview limit");
                Map<Integer,Object> fields=Wire.fields(body);
                long status=Wire.number(fields,2);
                if(status!=0) throw new IllegalStateException("Flipper storage returned status "+status);
                if(fields.containsKey(response)) {
                    Wire.Reader r=new Wire.Reader(Wire.data(fields,response));
                    while(r.left()>0) {
                        long tag=r.vint();
                        if(tag==10) file.accept(r.take(Math.toIntExact(r.vint())));
                        else if((tag&7)==0) r.vint();
                        else if((tag&7)==2) r.take(Math.toIntExact(r.vint()));
                        else if((tag&7)==1) r.take(8);
                        else if((tag&7)==5) r.take(4);
                        else throw new IllegalArgumentException("Unsupported storage field");
                    }
                } else throw new IllegalStateException("Missing storage response");
                if(Wire.number(fields,3)==0) return;
            }
        } finally {storageReads.remove(id);}
    }
    /** Collect a multi-frame query by command ID without treating an early frame as an ACK. */
    public void query(int request,int response,byte[] payload,java.util.function.Consumer<byte[]> consume) throws Exception {
        int id=sequence.incrementAndGet();
        BlockingQueue<byte[]> queue=new ArrayBlockingQueue<>(2048);
        storageReads.put(id,queue);
        try {
            transport.send(Wire.frame(id,request,payload));
            for(int count=0;count<2048;count++) {
                byte[] body=queue.poll(8,TimeUnit.SECONDS);
                if(body==null || body.length==0) throw new IllegalStateException("Flipper RPC interrupted");
                Map<Integer,Object> fields=Wire.fields(body);
                int status=(int)Wire.number(fields,2);
                if(status!=0)throw new IllegalStateException("Flipper returned status "+status);
                if(fields.containsKey(response))consume.accept(Wire.data(fields,response));
                else if(!fields.containsKey(4))throw new IllegalStateException("Unexpected Flipper RPC response");
                if(Wire.number(fields,3)==0)return;
            }
            throw new IllegalStateException("Too many Flipper RPC frames");
        } finally {storageReads.remove(id);}
    }

    /** Send a storage write as one command ID, awaiting the final storage status. */
    public void writeFile(String path,byte[] bytes) throws Exception {
        if(bytes.length==0 || bytes.length>512*1024)throw new IllegalArgumentException("Invalid file size");
        int id=sequence.incrementAndGet();
        CompletableFuture<Integer> future=new CompletableFuture<>();
        acks.put(id,future);
        try {
            for(int offset=0;offset<bytes.length;offset+=512) {
                int end=Math.min(bytes.length,offset+512);
                byte[] payload=Wire.cat(Wire.str(1,path),Wire.bytes(2,Wire.bytes(4,Arrays.copyOfRange(bytes,offset,end))));
                transport.send(Wire.frame(id,11,payload,end<bytes.length));
                if(future.isDone() && end<bytes.length)throw new IllegalStateException("Flipper ended the write early: "+future.get());
            }
            int status=future.get(8,TimeUnit.SECONDS);
            if(status!=0)throw new IllegalStateException("Flipper storage write returned status "+status);
        } finally {acks.remove(id);}
    }

    public void feed(byte[] bytes) {
        for(byte[] body:frames.feed(bytes)) {
            Map<Integer,Object> m=Wire.fields(body);int id=(int)Wire.number(m,1),status=(int)Wire.number(m,2);
            BlockingQueue<byte[]> chunks=storageReads.get(id);
            if(chunks!=null){if(!chunks.offer(body)){chunks.clear();chunks.offer(new byte[0]);}continue;}
            CompletableFuture<Integer> ack=acks.remove(id);if(ack!=null)ack.complete(status);
            if(m.containsKey(65)) {
                byte[] packet=Wire.data(Wire.fields(Wire.data(m,65)),1);
                if(packet.length<7||packet[0]!=1)continue;
                int request=(int)new Wire.Reader(Arrays.copyOfRange(packet,2,6)).u32();
                CompletableFuture<byte[]> result=responses.remove(request);if(result!=null)result.complete(packet);
            }
            if(m.containsKey(58) && Wire.number(Wire.fields(Wire.data(m,58)),1)==0)onRemoteExit.run();
        }
    }
    public int start()throws Exception {
        return rpc(16,Wire.cat(Wire.str(1,"KAT Pocket Remote"),Wire.str(2,"RPC")));
    }
    public int rpc(int kind,byte[] payload)throws Exception {
        int id=sequence.incrementAndGet();CompletableFuture<Integer> future=new CompletableFuture<>();acks.put(id,future);
        try{transport.send(Wire.frame(id,kind,payload));return future.get(8,TimeUnit.SECONDS);}
        finally{acks.remove(id);}
    }
    public byte[] call(int op,byte[] payload)throws Exception {
        int id=sequence.incrementAndGet();CompletableFuture<byte[]> result=new CompletableFuture<>();responses.put(id,result);
        byte[] packet=Wire.cat(new byte[]{1,(byte)op},Wire.le(id),payload);
        CompletableFuture<Integer> ack=new CompletableFuture<>();acks.put(id,ack);
        try {
            transport.send(Wire.frame(id,65,Wire.bytes(1,packet)));
            byte[] reply=result.get(8,TimeUnit.SECONDS);
            int rpcStatus=ack.get(3,TimeUnit.SECONDS);
            if(rpcStatus!=0)throw new IllegalStateException("RPC error "+rpcStatus);
            if((reply[1]&255)!=(op|128))throw new IllegalStateException("Mismatched reply");
            int status=reply[6]&255;
            if(status!=0)throw new IllegalStateException(new String[]{"OK","Invalid request","Busy: stop recording or try again","Record not found","SD operation failed","Unsupported file or operation"}[Math.min(status,5)]);
            return Arrays.copyOfRange(reply,7,reply.length);
        } finally {responses.remove(id);acks.remove(id);}
    }
    public void fail(Throwable error){for(BlockingQueue<byte[]> q:storageReads.values()){q.clear();q.offer(new byte[0]);}for(CompletableFuture<?> f:acks.values())f.completeExceptionally(error);for(CompletableFuture<?> f:responses.values())f.completeExceptionally(error);acks.clear();responses.clear();}
}
