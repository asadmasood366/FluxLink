package com.fluxlink.diagnostic;
import android.content.*;
import android.database.Cursor;
import android.net.*;
import android.os.*;
import android.provider.*;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

final class ParallelFiles {
 static final String CMD="FluxLink-parallel-v8";
 static final int PART=32*1024*1024,PROBE=4*1024*1024,MAX_PARTS=4096;
 static final long MAX=1L*PART*MAX_PARTS;
 final FileTransfer owner; final File root;
 final Object commitLock=new Object();
 final Set<String> active=Collections.newSetFromMap(new ConcurrentHashMap<String,Boolean>());
 ParallelFiles(FileTransfer f,File root){owner=f;this.root=root;root.mkdirs();}
 static void ack(FileTransfer.Session s)throws Exception{s.write(new byte[]{1},1);s.flush();}
 static void requireAck(FileTransfer.Session s)throws Exception{if(!Arrays.equals(s.read(),new byte[]{1}))throw new IOException("Receiver rejected request");}
 static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte v:b)s.append(String.format(Locale.US,"%02x",v&255));return s.toString();}
 static byte[] meta(int op,String id,String name,long length,int index)throws IOException{
  ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(b);d.writeByte(op);d.writeUTF(id);d.writeUTF(name);d.writeLong(length);d.writeInt(index);d.flush();return b.toByteArray();
 }
 static int parts(long n){return (int)((n+PART-1)/PART);}
 static int partLength(long n,int i){return (int)Math.min(PART,n-(long)i*PART);}
 File folder(String id,String name,long size)throws Exception{if(!id.matches("[0-9a-f]{64}")||size<=0||size>MAX)throw new IOException("Invalid parallel metadata");return new File(root,id+"-"+hex(Nearby.hash((name+"\n"+size).getBytes(java.nio.charset.StandardCharsets.UTF_8))));}
 File part(File dir,int i){return new File(dir,i+".part");}
 boolean has(File dir,long size,int i){File f=part(dir,i);return f.isFile()&&f.length()==partLength(size,i);}
 void receive(FileTransfer.Session s)throws Exception{
  DataInputStream d=new DataInputStream(new ByteArrayInputStream(s.read()));int op=d.readUnsignedByte();String id=d.readUTF(),name=FileTransfer.safeName(d.readUTF());long size=d.readLong();int index=d.readInt();if(d.available()!=0)throw new IOException("Invalid command");
  if(op==0){ack(s);return;}
  if(op==1){int total=0;while(total<PROBE){byte[] b=s.read();if(b.length==0||total+b.length>PROBE)throw new IOException("Invalid probe");total+=b.length;}ack(s);return;}
  File dir=folder(id,name,size);
  if(op==2){synchronized(commitLock){prune();if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Cannot create partial storage");dir.setLastModified(System.currentTimeMillis());byte[] map=new byte[parts(size)];for(int i=0;i<map.length;i++)if(has(dir,size,i))map[i]=1;s.write(map,map.length);s.flush();}return;}
  if(op==3){
   if(index<0||index>=parts(size)||!dir.isDirectory())throw new IOException("Invalid chunk");
   String slot=dir.getName()+"/"+index;if(!active.add(slot))throw new IOException("Chunk already active");
   File temp=new File(dir,index+"."+UUID.randomUUID()+".tmp");try{
    if(has(dir,size,index)){s.write(new byte[]{2},1);s.flush();return;}
    int expected=partLength(size,index);if(root.getUsableSpace()<expected+64L*1024*1024)throw new IOException("Insufficient staging space");ack(s);
    try(FileOutputStream out=new FileOutputStream(temp)){int count=0;while(count<expected){byte[] b=s.read();if(b.length==0||count+b.length>expected)throw new IOException("Invalid chunk length");out.write(b);count+=b.length;}out.getFD().sync();}
    synchronized(commitLock){if(!temp.renameTo(part(dir,index)))throw new IOException("Cannot store verified chunk");dir.setLastModified(System.currentTimeMillis());}ack(s);long stored=0;for(int j=0;j<parts(size);j++)if(has(dir,size,j))stored+=partLength(size,j);owner.log.accept(String.format(Locale.US,"Receiving %s: %.1f MB / %.1f MB (verified chunks)",name,stored/1e6,size/1e6));
   }finally{temp.delete();active.remove(slot);}return;
  }
  if(op==4){synchronized(commitLock){
   if(!dir.isDirectory())throw new IOException("Partial transfer missing");if(active.stream().anyMatch(x->x.startsWith(dir.getName()+"/")))throw new IOException("Chunks still in flight");if(root.getUsableSpace()<size+64L*1024*1024)throw new IOException("Insufficient space to assemble file");
   for(int i=0;i<parts(size);i++)if(!has(dir,size,i))throw new IOException("Missing chunk "+i);
   ContentValues cv=new ContentValues();cv.put(MediaStore.MediaColumns.DISPLAY_NAME,name);cv.put(MediaStore.MediaColumns.MIME_TYPE,"application/octet-stream");cv.put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/FluxLink");cv.put(MediaStore.MediaColumns.IS_PENDING,1);
   Uri pending=owner.resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,cv);if(pending==null)throw new IOException("Cannot create output");boolean done=false;long start=System.nanoTime();try{
    MessageDigest sha=MessageDigest.getInstance("SHA-256");byte[] b=new byte[FileTransfer.CHUNK];long count=0;
    try(OutputStream out=owner.resolver.openOutputStream(pending,"w")){if(out==null)throw new IOException("Cannot open output");for(int i=0;i<parts(size);i++)try(InputStream in=new FileInputStream(part(dir,i))){int n;while((n=in.read(b))!=-1){out.write(b,0,n);sha.update(b,0,n);count+=n;}}}
    if(count!=size||!id.equals(hex(sha.digest()))){delete(dir);throw new IOException("Whole-file hash mismatch; restart required");}
    ContentValues publish=new ContentValues();publish.put(MediaStore.MediaColumns.IS_PENDING,0);if(owner.resolver.update(pending,publish,null,null)!=1)throw new IOException("Cannot publish output");done=true;delete(dir);ack(s);owner.log.accept(FileTransfer.progress("Saved Downloads/FluxLink/"+name,size,size,start));
   }finally{if(!done)owner.resolver.delete(pending,null,null);}
  }return;}
  throw new IOException("Unknown parallel operation");
 }
 void prune(){File[] dirs=root.listFiles();if(dirs==null)return;long cutoff=System.currentTimeMillis()-24L*3600000;for(File d:dirs)if(d.isDirectory()&&d.lastModified()<cutoff&&active.stream().noneMatch(x->x.startsWith(d.getName()+"/")))delete(d);}
 static void delete(File d){File[] files=d.listFiles();if(files!=null)for(File f:files)f.delete();d.delete();}
 interface Work<T>{T run(FileTransfer.Session s)throws Exception;}
 <T>T call(String dst,String source,byte[] key,Network net,AtomicBoolean cancelled,int timeout,Work<T> work)throws Exception{
  if(cancelled.get())throw new IOException("Cancelled");
  try(Socket socket=net==null?new Socket():net.getSocketFactory().createSocket()){
   owner.sockets.add(socket);owner.outgoing.add(socket);
   try{if(cancelled.get())throw new IOException("Cancelled");if(net==null&&!source.isEmpty())socket.bind(new InetSocketAddress(source,0));socket.setSendBufferSize(1024*1024);socket.connect(new InetSocketAddress(dst,FileTransfer.PORT),3500);FileTransfer.Session s=new FileTransfer.Session(socket,key,true);socket.setSoTimeout(timeout);byte[] h=FileTransfer.header(CMD,-3);s.write(h,h.length);s.flush();return work.run(s);}finally{owner.sockets.remove(socket);owner.outgoing.remove(socket);}
  }
 }
 void command(FileTransfer.Session s,int op,String id,String name,long size,int index)throws Exception{byte[] m=meta(op,id,name,size,index);s.write(m,m.length);s.flush();}
 boolean supported(String dst,String source,byte[] key,Network net,AtomicBoolean cancelled){try{return call(dst,source,key,net,cancelled,3000,s->{command(s,0,"","",0,0);requireAck(s);return true;});}catch(Exception e){return false;}}
 double probe(String dst,String source,byte[] key,Network net,AtomicBoolean cancelled,int lanes)throws Exception{
  ExecutorService ex=Executors.newFixedThreadPool(lanes);long start=System.nanoTime();try{List<Future<?>> fs=new ArrayList<>();for(int i=0;i<lanes;i++)fs.add(ex.submit(()->{call(dst,source,key,net,cancelled,6000,s->{command(s,1,"","",0,0);byte[] b=new byte[FileTransfer.CHUNK];for(int n=0;n<PROBE;n+=b.length){if(cancelled.get())throw new IOException("Cancelled");s.write(b,b.length);}s.flush();requireAck(s);return null;});return null;}));for(Future<?> f:fs)f.get();return lanes*PROBE/1e6/Math.max(.001,(System.nanoTime()-start)/1e9);}finally{ex.shutdownNow();}
 }
 int tune(String dst,String source,byte[] key,Network net,AtomicBoolean cancelled){int winner=1;double best=0;for(int n:new int[]{1,2,4})try{double rate=probe(dst,source,key,net,cancelled,n);owner.log.accept(String.format(Locale.US,"Link probe: %d stream(s), %.1f MB/s",n,rate));if(rate>best*1.10){best=rate;winner=n;}}catch(Exception e){break;}return winner;}
 boolean send(Uri uri,String dst,String source,byte[] key,Network net,AtomicBoolean cancelled)throws Exception{
  String name="received-file";long size=-1;try(Cursor c=owner.resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){if(c!=null&&c.moveToFirst()){if(!c.isNull(0))name=FileTransfer.safeName(c.getString(0));if(!c.isNull(1))size=c.getLong(1);}}
  if(size<128L*1024*1024||size>MAX||!supported(dst,source,key,net,cancelled))return false;
  try{ParcelFileDescriptor fd=owner.resolver.openFileDescriptor(uri,"r");if(fd==null)return false;try(FileInputStream in=new ParcelFileDescriptor.AutoCloseInputStream(fd)){if(in.getChannel().size()!=size)return false;in.getChannel().position(0);}}catch(Exception e){return false;}
  final String fn=name;final long len=size;owner.log.accept("Preparing SHA-256 for resumable transfer: "+fn);
  MessageDigest sha=MessageDigest.getInstance("SHA-256");long read=0;try(InputStream in=owner.resolver.openInputStream(uri)){if(in==null)throw new IOException("Cannot open source");byte[] b=new byte[FileTransfer.CHUNK];int n;while((n=in.read(b))!=-1){if(cancelled.get())throw new IOException("Cancelled");sha.update(b,0,n);read+=n;}}
  if(read!=len)throw new IOException("Source size changed");final String id=hex(sha.digest());
  byte[] map=call(dst,source,key,net,cancelled,10000,s->{command(s,2,id,fn,len,0);return s.read();});if(map.length!=parts(len))throw new IOException("Invalid resume map");
  AtomicLong bytes=new AtomicLong();List<Integer> todo=new ArrayList<>();for(int i=0;i<map.length;i++){if(map[i]==1)bytes.addAndGet(partLength(len,i));else todo.add(i);}
  long resumed=bytes.get();if(resumed>0)owner.log.accept("Resuming "+fn+" from "+resumed/1000000+" MB of verified chunks");
  int lanes=Math.min(Math.max(1,todo.size()),tune(dst,source,key,net,cancelled));owner.log.accept("Parallel engine: "+lanes+" selected stream(s)");
  long start=System.nanoTime();ExecutorService ex=Executors.newFixedThreadPool(lanes);
  try{List<Future<?>> tasks=new ArrayList<>();for(int i:todo)tasks.add(ex.submit(()->{
   Exception failure=null;for(int attempt=0;attempt<3;attempt++)try{
    call(dst,source,key,net,cancelled,30000,s->{command(s,3,id,fn,len,i);byte[] ready=s.read();if(Arrays.equals(ready,new byte[]{2}))return null;if(!Arrays.equals(ready,new byte[]{1}))throw new IOException("Chunk refused");
     ParcelFileDescriptor fd=owner.resolver.openFileDescriptor(uri,"r");if(fd==null)throw new IOException("Source unavailable");try(FileInputStream in=new ParcelFileDescriptor.AutoCloseInputStream(fd)){FileChannel channel=in.getChannel();channel.position((long)i*PART);byte[] b=new byte[FileTransfer.CHUNK];int remaining=partLength(len,i);while(remaining>0){if(cancelled.get())throw new IOException("Cancelled");int n=in.read(b,0,Math.min(b.length,remaining));if(n<0)throw new EOFException();if(n==0)continue;s.write(b,n);remaining-=n;}s.flush();requireAck(s);}return null;});
    long count=bytes.addAndGet(partLength(len,i));double secs=Math.max(.001,(System.nanoTime()-start)/1e9);owner.log.accept(String.format(Locale.US,"Sending %s: %.1f MB / %.1f MB | %.1f MB/s",fn,count/1e6,len/1e6,(count-resumed)/1e6/secs));return null;
   }catch(Exception e){failure=e;if(cancelled.get())break;Thread.sleep(300L*(attempt+1));}throw failure==null?new IOException("Chunk failed"):failure;
  }));for(Future<?> f:tasks)f.get();}
  finally{ex.shutdownNow();if(!ex.awaitTermination(35,TimeUnit.SECONDS))owner.cancelSending();}
  owner.log.accept("Verifying and assembling "+fn+" on receiver…");
  call(dst,source,key,net,cancelled,300000,s->{command(s,4,id,fn,len,0);requireAck(s);return null;});
  double secs=Math.max(.001,(System.nanoTime()-start)/1e9);owner.log.accept(String.format(Locale.US,"Sent and verified %s: %.1f MB / %.1f MB | %.1f MB/s",fn,len/1e6,len/1e6,(len-resumed)/1e6/secs));return true;
 }
}
