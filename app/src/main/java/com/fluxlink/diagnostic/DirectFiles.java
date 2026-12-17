package com.fluxlink.diagnostic;

import android.content.*;
import android.database.Cursor;
import android.net.*;
import android.os.*;
import android.provider.*;
import android.util.AtomicFile;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Versioned direct-to-MediaStore engine. Only authenticated file sessions reach this class. */
final class DirectFiles {
 static final String CMD="FluxLink-direct-v9", CMD64="FluxLink-direct-v10";
 final String protocol; final int PART;
 static final int PROBE=4*1024*1024;
 static final long MAX=128L*1024*1024*1024, TTL=24L*3600000;
 final FileTransfer owner; final File root; volatile boolean concurrentVerify=false;
 volatile int maxLanes=8,bufferMode=0; volatile boolean largeRecords=true;
 static final int MIB=1024*1024;
 final Map<String,State> states=new ConcurrentHashMap<>();
 final ExecutorService hashing=Executors.newFixedThreadPool(2);
 final Map<String,Tuning> tuning=new ConcurrentHashMap<>();
 static final class Tuning{final int lanes,buffer;final long at=SystemClock.elapsedRealtime();Tuning(int n,int b){lanes=n;buffer=b;}}
 final class State {
  final File file;final String id,name;final long size;final Uri uri;final byte[] map;
  final Set<Integer> writing=new HashSet<>();final Object hashLock=new Object();final AtomicBoolean scheduled=new AtomicBoolean();
  MessageDigest hash;int hashed;String digest;volatile boolean published;long lastReport;long started=System.nanoTime();
  State(File f,String i,String n,long z,Uri u,byte[] m,boolean p)throws Exception{file=f;id=i;name=n;size=z;uri=u;map=m;published=p;hash=MessageDigest.getInstance("SHA-256");}
  synchronized void persist()throws IOException{AtomicFile a=new AtomicFile(file);FileOutputStream raw=a.startWrite();try{DataOutputStream d=new DataOutputStream(raw);d.writeUTF(id);d.writeUTF(name);d.writeLong(size);d.writeUTF(uri.toString());d.writeBoolean(published);d.writeInt(map.length);d.write(map);d.flush();a.finishWrite(raw);}catch(IOException|RuntimeException e){a.failWrite(raw);throw e;}}
  synchronized long bytes(){long n=0;for(int i=0;i<map.length;i++)if(map[i]==1)n+=length(size,i);return n;}
  synchronized boolean complete(){for(byte b:map)if(b!=1)return false;return writing.isEmpty();}
 }
 DirectFiles(FileTransfer f,File dir){this(f,dir,false);}
 DirectFiles(FileTransfer f,File dir,boolean wide){owner=f;root=dir;protocol=wide?CMD64:CMD;PART=(wide?64:32)*MIB;root.mkdirs();}
 static int partsFor(long n,int part){return(int)((n+part-1)/part);}
 int parts(long n){return partsFor(n,PART);}
 static int lengthFor(long size,int i,int part){return(int)Math.min(part,size-(long)i*part);}
 int length(long size,int i){return lengthFor(size,i,PART);}
 static String hex(byte[] b){return ParallelFiles.hex(b);}
 static void ack(FileTransfer.Session s)throws Exception{ParallelFiles.ack(s);}
 static void requireAck(FileTransfer.Session s)throws Exception{ParallelFiles.requireAck(s);}
 static byte[] index(int i){return ByteBuffer.allocate(4).putInt(i).array();}
 static String nameKey(String id,String name,long size)throws Exception{if(!id.matches("[0-9a-f]{64}")||size<=0||size>MAX)throw new IOException("Invalid file identity");return id+"-"+hex(Nearby.hash((name+"\n"+size).getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
 State read(File f)throws Exception{try(DataInputStream d=new DataInputStream(new AtomicFile(f).openRead())){String id=d.readUTF(),name=d.readUTF();long size=d.readLong();Uri u=Uri.parse(d.readUTF());boolean published=d.readBoolean();int n=d.readInt();if(size<=0||size>MAX||n!=parts(size)||!f.getName().equals(nameKey(id,name,size)+".map")||!"media".equals(u.getAuthority()))throw new IOException("Invalid resume journal");byte[] m=new byte[n];d.readFully(m);return new State(f,id,name,size,u,m,published);}}
 boolean exists(Uri uri){try(Cursor c=owner.resolver.query(uri,new String[]{MediaStore.MediaColumns.IS_PENDING},null,null,null)){return c!=null&&c.moveToFirst();}catch(Exception e){return false;}}
 boolean isPublished(Uri uri){try(Cursor c=owner.resolver.query(uri,new String[]{MediaStore.MediaColumns.IS_PENDING},null,null,null)){return c!=null&&c.moveToFirst()&&c.getInt(0)==0;}catch(Exception e){return false;}}
 synchronized void prune(){File[] entries=root.listFiles((d,n)->n.endsWith(".map"));if(entries==null)return;long now=System.currentTimeMillis();for(File f:entries)if(now-f.lastModified()>TTL){try{State st=states.get(f.getName());if(st==null)st=read(f);synchronized(st){if(!st.writing.isEmpty()||st.scheduled.get())continue;if(!st.published&&!isPublished(st.uri))owner.resolver.delete(st.uri,null,null);new AtomicFile(f).delete();states.remove(f.getName());}}catch(Exception ignored){}}}
 synchronized State state(String id,String name,long size,boolean create)throws Exception{
  File f=new File(root,nameKey(id,name,size)+".map");State st=states.get(f.getName());
  if(st!=null){
   if(!create||(!st.published&&exists(st.uri)))return st;
   // A new send of a completed file must transfer fresh data. Keep the published download.
   new AtomicFile(f).delete();states.remove(f.getName());st=null;
  }
  if(f.exists()||new File(f.getPath()+".bak").exists()){
   st=read(f);if(exists(st.uri)){
    if(isPublished(st.uri)&&st.complete())st.published=true;
    if(!create||!st.published){states.put(f.getName(),st);return st;}
   }
   new AtomicFile(f).delete();st=null;
  }
  if(!create)throw new IOException("Resume state not found");
  if(Environment.getExternalStorageDirectory().getUsableSpace()<size+64L*1024*1024)throw new IOException("Not enough free storage");
  ContentValues cv=new ContentValues();cv.put(MediaStore.MediaColumns.DISPLAY_NAME,name);cv.put(MediaStore.MediaColumns.MIME_TYPE,"application/octet-stream");cv.put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/FluxLink");cv.put(MediaStore.MediaColumns.IS_PENDING,1);
  Uri pending=owner.resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,cv);if(pending==null)throw new IOException("Cannot create destination");
  try{ParcelFileDescriptor fd=owner.resolver.openFileDescriptor(pending,"rw");if(fd==null)throw new IOException("Cannot open destination");
   try(ParcelFileDescriptor descriptor=fd){android.system.Os.ftruncate(descriptor.getFileDescriptor(),size);}
   st=new State(f,id,name,size,pending,new byte[parts(size)],false);st.persist();states.put(f.getName(),st);return st;
  }catch(Exception e){owner.resolver.delete(pending,null,null);throw e;}
 }
 synchronized boolean hasPending(String id,String name,long size)throws Exception{File f=new File(root,nameKey(id,name,size)+".map");if(!states.containsKey(f.getName())&&!f.exists()&&!new File(f.getPath()+".bak").exists())return false;State st=state(id,name,size,false);return !st.published&&!isPublished(st.uri)&&exists(st.uri);}
 void verifyAvailable(State st)throws Exception{synchronized(st.hashLock){
  if(st.digest!=null||st.published)return;
  ParcelFileDescriptor fd=owner.resolver.openFileDescriptor(st.uri,"r");if(fd==null)throw new IOException("Cannot verify destination");
  try(FileInputStream input=new ParcelFileDescriptor.AutoCloseInputStream(fd)){FileChannel ch=input.getChannel();ch.position((long)st.hashed*PART);byte[] b=new byte[1024*1024];while(st.hashed<st.map.length){
   synchronized(st){if(st.map[st.hashed]!=1)break;}
   int remain=length(st.size,st.hashed);while(remain>0){int n=input.read(b,0,Math.min(b.length,remain));if(n<0)throw new EOFException("Destination truncated");if(n==0)continue;st.hash.update(b,0,n);remain-=n;}st.hashed++;
  }if(st.hashed==st.map.length)st.digest=hex(st.hash.digest());
  }catch(Exception e){st.hash=MessageDigest.getInstance("SHA-256");st.hashed=0;st.digest=null;throw e;}
 }}
 void schedule(State st){if(!concurrentVerify||st.published||!st.scheduled.compareAndSet(false,true))return;hashing.execute(()->{boolean ok=false;try{verifyAvailable(st);ok=true;}catch(Exception ignored){}finally{st.scheduled.set(false);if(ok&&!st.published){boolean more;synchronized(st.hashLock){synchronized(st){more=st.hashed<st.map.length&&st.map[st.hashed]==1;}}if(more)schedule(st);}}});}
 void receive(FileTransfer.Session s)throws Exception{
  DataInputStream d=new DataInputStream(new ByteArrayInputStream(s.read()));int op=d.readUnsignedByte();String id=d.readUTF(),name=FileTransfer.safeName(d.readUTF());long size=d.readLong();int unused=d.readInt();if(d.available()!=0)throw new IOException("Bad direct command");
  if(op==0){ack(s);return;}
  if(op==8&&protocol.equals(CMD64)){boolean pending=owner.direct.hasPending(id,name,size);s.write(new byte[]{(byte)(pending?1:0)},1);s.flush();return;}
  if(op==5){byte[] caps=ByteBuffer.allocate(4).putInt(FileTransfer.MAX_DATA_LANES).array();s.write(caps,caps.length);s.flush();return;}
  if(op==6){byte[] caps=ByteBuffer.allocate(4).putInt(Runtime.getRuntime().maxMemory()<192L*MIB?FileTransfer.CHUNK:FileTransfer.MAX_RECORD).array();s.write(caps,caps.length);s.flush();return;}
  if(op==1){int count=0;while(count<PROBE){byte[] b=s.read();if(b.length==0||count+b.length>PROBE)throw new IOException("Bad probe");count+=b.length;}ack(s);return;}
  if(op==2){prune();State st=state(id,name,size,true);synchronized(st){st.persist();s.write(st.map.clone(),st.map.length);s.flush();}schedule(st);return;}
  State st=state(id,name,size,false);
  if(op==3){int record=unused==0?FileTransfer.CHUNK:unused;if(record!=FileTransfer.CHUNK&&record!=FileTransfer.MAX_RECORD)throw new IOException("Unsupported record size");byte[] plain=new byte[record+16];ack(s);ParcelFileDescriptor fd=owner.resolver.openFileDescriptor(st.uri,"rw");if(fd==null)throw new IOException("Destination unavailable");
   try(FileOutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(fd)){FileChannel ch=out.getChannel();for(;;){
    byte[] v=s.read();if(v.length!=4)throw new IOException("Invalid chunk index");int i=ByteBuffer.wrap(v).getInt();if(i==-1){ack(s);return;}if(i<0||i>=st.map.length)throw new IOException("Invalid chunk index");
    synchronized(st){if(st.map[i]==1){s.write(new byte[]{2},1);s.flush();continue;}if(st.published||!st.writing.add(i))throw new IOException("Chunk unavailable");}
    try{ack(s);int remaining=length(st.size,i);ch.position((long)i*PART);while(remaining>0){int n=s.readInto(plain);if(n<=0||n>record||n>remaining)throw new IOException("Bad chunk length");out.write(plain,0,n);remaining-=n;}ch.force(false);
     synchronized(st){st.map[i]=1;try{st.persist();}catch(Exception e){st.map[i]=0;throw e;}st.writing.remove(i);long now=System.nanoTime();if(now-st.lastReport>500_000_000L){st.lastReport=now;owner.log.accept(FileTransfer.progress("Receiving "+name,st.bytes(),size,st.started));}}
     schedule(st);ack(s);
    }finally{synchronized(st){st.writing.remove(i);}}
   }}
  }
  if(op==4){synchronized(st){if(!st.complete())throw new IOException("Missing chunks");if(st.published){ack(s);return;}}
   owner.log.accept("Receiving "+name+" • verifying SHA-256");
   verifyAvailable(st);
   synchronized(st){if(st.published){ack(s);return;}if(!id.equals(st.digest)){owner.resolver.delete(st.uri,null,null);new AtomicFile(st.file).delete();states.remove(st.file.getName());throw new IOException("Whole-file SHA-256 mismatch; restart required");}
    ContentValues done=new ContentValues();done.put(MediaStore.MediaColumns.IS_PENDING,0);if(owner.resolver.update(st.uri,done,null,null)!=1)throw new IOException("Cannot publish verified file");st.published=true;st.persist();ack(s);owner.log.accept(FileTransfer.progress("Saved Downloads/FluxLink/"+name,size,size,st.started));
   }return;
  }
  throw new IOException("Unsupported direct operation");
 }
 interface Work<T>{T run(FileTransfer.Session s)throws Exception;}
 <T>T call(String dst,String source,byte[] key,Network net,AtomicBoolean cancel,int timeout,Work<T> work)throws Exception{return call(dst,source,key,net,cancel,timeout,2*MIB,work);}
 <T>T call(String dst,String source,byte[] key,Network net,AtomicBoolean cancel,int timeout,int buffer,Work<T> work)throws Exception{
  if(cancel.get())throw new IOException("Cancelled");try(Socket socket=net==null?new Socket():net.getSocketFactory().createSocket()){
   owner.sockets.add(socket);owner.outgoing.add(socket);try{if(cancel.get())throw new IOException("Cancelled");if(net==null&&!source.isEmpty())socket.bind(new InetSocketAddress(source,0));socket.setSendBufferSize(buffer);socket.connect(new InetSocketAddress(dst,FileTransfer.PORT),3500);FileTransfer.Session s=new FileTransfer.Session(socket,key,true);socket.setSoTimeout(timeout);byte[] h=FileTransfer.header(protocol,-4);s.write(h,h.length);s.flush();return work.run(s);}finally{owner.sockets.remove(socket);owner.outgoing.remove(socket);}
  }
 }
 void command(FileTransfer.Session s,int op,String id,String name,long size)throws Exception{command(s,op,id,name,size,0);}
 void command(FileTransfer.Session s,int op,String id,String name,long size,int extra)throws Exception{byte[] m=ParallelFiles.meta(op,id,name,size,extra);s.write(m,m.length);s.flush();}
 int remoteRecord(String dst,String source,byte[] key,Network net,AtomicBoolean cancel){if(!largeRecords||Runtime.getRuntime().maxMemory()<192L*MIB)return FileTransfer.CHUNK;try{return call(dst,source,key,net,cancel,3000,s->{command(s,6,"","",0);byte[] caps=s.read();return caps.length==4&&ByteBuffer.wrap(caps).getInt()>=FileTransfer.MAX_RECORD?FileTransfer.MAX_RECORD:FileTransfer.CHUNK;});}catch(Exception e){return FileTransfer.CHUNK;}}
 boolean supported(String dst,String source,byte[] key,Network net,AtomicBoolean cancel){try{return call(dst,source,key,net,cancel,3000,s->{command(s,0,"","",0);requireAck(s);return true;});}catch(Exception e){return false;}}
 double probe(String dst,String source,byte[] key,Network net,AtomicBoolean cancel,int lanes,int buffer)throws Exception{
  ExecutorService ex=Executors.newFixedThreadPool(lanes);long start=System.nanoTime();try{List<Future<?>> fs=new ArrayList<>();for(int i=0;i<lanes;i++)fs.add(ex.submit(()->{call(dst,source,key,net,cancel,5000,buffer,s->{command(s,1,"","",0);byte[] b=new byte[FileTransfer.CHUNK];for(int n=0;n<PROBE;n+=b.length){if(cancel.get())throw new IOException("Cancelled");s.write(b,b.length);}s.flush();requireAck(s);return null;});return null;}));for(Future<?> f:fs)f.get();return lanes*PROBE/1e6/Math.max(.001,(System.nanoTime()-start)/1e9);}finally{ex.shutdownNow();if(!ex.awaitTermination(12,TimeUnit.SECONDS))throw new IOException("Probe connections still active");}
 }
 int remoteLimit(String dst,String source,byte[] key,Network net,AtomicBoolean cancel){try{return call(dst,source,key,net,cancel,3000,s->{command(s,5,"","",0);byte[] caps=s.read();if(caps.length!=4)throw new IOException("Invalid capacity");return Math.max(1,Math.min(24,ByteBuffer.wrap(caps).getInt()));});}catch(Exception e){return 8;}}
 Tuning tune(String dst,String source,byte[] key,Network net,AtomicBoolean cancel){
  int cap=Math.min(maxLanes,remoteLimit(dst,source,key,net,cancel));if(Runtime.getRuntime().maxMemory()<192L*MIB)cap=Math.min(cap,8);else if(Runtime.getRuntime().maxMemory()<256L*MIB)cap=Math.min(cap,16);
  String k=dst+"|"+source+"|"+net+"|"+FileTransfer.encode(key)+"|"+cap+"|"+bufferMode;
  Tuning old=tuning.get(k);if(old!=null&&SystemClock.elapsedRealtime()-old.at<600000){owner.log.accept("Reusing tuned link: "+old.lanes+" streams • "+old.buffer/MIB+" MiB requested send buffer");return old;}
  int winner=1,buffer=bufferMode==0?1*MIB:bufferMode*MIB;double best=0;
  for(int n:new int[]{1,2,4,6,8,10,12,16,24})try{if(cancel.get())break;if(n>cap)continue;double rate=probe(dst,source,key,net,cancel,n,buffer);owner.log.accept(String.format(Locale.US,"Link probe: %d streams • %d MiB requested • %.1f MB/s",n,buffer/MIB,rate));if(rate>best*(n>8?1.18:1.07)){best=rate;winner=n;}}catch(Exception e){owner.log.accept("Stream probe stopped: "+e.getMessage());break;}
  if(bufferMode==0&&best>0&&!cancel.get()){
   // Compare buffer sizes at the winning lane count, including a fresh baseline.
   try{best=probe(dst,source,key,net,cancel,winner,1*MIB);}catch(Exception ignored){}
   for(int b:new int[]{2,4,8})try{if(cancel.get())break;double rate=probe(dst,source,key,net,cancel,winner,b*MIB);owner.log.accept(String.format(Locale.US,"Buffer probe: %d streams • %d MiB requested • %.1f MB/s",winner,b,rate));if(rate>best*1.12){best=rate;buffer=b*MIB;}}catch(Exception e){break;}
  }
  Tuning selected=new Tuning(winner,buffer);if(tuning.size()>64)tuning.clear();tuning.put(k,selected);return selected;
 }
 boolean send(Uri uri,String dst,String source,byte[] key,Network net,AtomicBoolean cancel)throws Exception{
  long totalStart=System.nanoTime();String name="received-file";long size=-1;try(Cursor c=owner.resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){if(c!=null&&c.moveToFirst()){if(!c.isNull(0))name=FileTransfer.safeName(c.getString(0));if(!c.isNull(1))size=c.getLong(1);}}
  if(size<128L*1024*1024||size>MAX||!supported(dst,source,key,net,cancel))return false;
  try{ParcelFileDescriptor fd=owner.resolver.openFileDescriptor(uri,"r");if(fd==null)return false;try(FileInputStream in=new ParcelFileDescriptor.AutoCloseInputStream(fd)){if(in.getChannel().size()!=size)return false;in.getChannel().position(0);}}catch(Exception e){return false;}
  final String fn=name;final long len=size;owner.log.accept("Sending "+fn+" • preparing integrity and link");
  Future<Integer> recordFuture=java.util.concurrent.CompletableFuture.supplyAsync(()->remoteRecord(dst,source,key,net,cancel));Future<Tuning> tune=java.util.concurrent.CompletableFuture.supplyAsync(()->tune(dst,source,key,net,cancel));MessageDigest sha=MessageDigest.getInstance("SHA-256");long count=0;try(InputStream in=owner.resolver.openInputStream(uri)){if(in==null)throw new IOException("Source unavailable");byte[] b=new byte[1024*1024];int n;while((n=in.read(b))!=-1){if(cancel.get())throw new IOException("Cancelled");sha.update(b,0,n);count+=n;}}
  if(count!=len)throw new IOException("Source changed");final String id=hex(sha.digest());Tuning chosen=tune.get();final int record=recordFuture.get();
  if(protocol.equals(CMD64)&&call(dst,source,key,net,cancel,3000,s->{command(s,8,id,fn,len);byte[] reply=s.read();if(reply.length!=1||(reply[0]!=0&&reply[0]!=1))throw new IOException("Invalid resume capability");return reply[0]==1;}))return false;
  byte[] map=call(dst,source,key,net,cancel,15000,s->{command(s,2,id,fn,len);return s.read();});if(map.length!=parts(len))throw new IOException("Invalid resume map");
  ConcurrentLinkedQueue<Integer> queue=new ConcurrentLinkedQueue<>();AtomicLong bytes=new AtomicLong();for(int i=0;i<map.length;i++){if(map[i]==1)bytes.addAndGet(length(len,i));else if(map[i]==0)queue.add(i);else throw new IOException("Bad resume map");}
  long resumed=bytes.get();int lanes=Math.min(chosen.lanes,Math.max(1,queue.size()));owner.log.accept("Direct engine: "+(queue.isEmpty()?0:lanes)+" data streams • "+chosen.buffer/MIB+" MiB requested send buffer • "+record/1024+" KiB encrypted records • resumed "+resumed/1000000+" MB");
  long start=System.nanoTime();AtomicLong last=new AtomicLong();AtomicReference<Exception> fatal=new AtomicReference<>();ExecutorService ex=Executors.newFixedThreadPool(lanes);
  try{List<Future<?>> jobs=new ArrayList<>();for(int lane=0;lane<lanes;lane++)jobs.add(ex.submit(()->{
   for(int attempt=0;attempt<4&&!queue.isEmpty()&&!cancel.get()&&fatal.get()==null;attempt++){
    AtomicReference<Integer> current=new AtomicReference<>();try{
     call(dst,source,key,net,cancel,30000,chosen.buffer,s->{command(s,3,id,fn,len,record==FileTransfer.CHUNK?0:record);requireAck(s);
      ParcelFileDescriptor fd=owner.resolver.openFileDescriptor(uri,"r");if(fd==null)throw new IOException("Source unavailable");
      try(FileInputStream in=new ParcelFileDescriptor.AutoCloseInputStream(fd)){FileChannel ch=in.getChannel();byte[] b=new byte[record];Integer i;while(!cancel.get()&&fatal.get()==null&&(i=queue.poll())!=null){current.set(i);byte[] ix=index(i);s.write(ix,ix.length);s.flush();byte[] ready=s.read();if(Arrays.equals(ready,new byte[]{1})){ch.position((long)i*PART);int remain=length(len,i);while(remain>0){if(cancel.get()||fatal.get()!=null)throw new IOException("Cancelled");int n=in.read(b,0,Math.min(b.length,remain));if(n<0)throw new EOFException("Source changed");if(n==0)continue;s.write(b,n);remain-=n;}s.flush();requireAck(s);}else if(!Arrays.equals(ready,new byte[]{2}))throw new IOException("Chunk rejected");
       current.set(null);long done=bytes.addAndGet(length(len,i));long now=System.nanoTime(),prev=last.get();if((now-prev>350_000_000L||done==len)&&last.compareAndSet(prev,now))owner.log.accept(String.format(Locale.US,"Sending %s: %.1f MB / %.1f MB | %.1f MB/s",fn,done/1e6,len/1e6,(done-resumed)/1e6/Math.max(.001,(now-start)/1e9)));
      }byte[] end=index(-1);s.write(end,end.length);s.flush();requireAck(s);}return null;});return null;
    }catch(Exception e){Integer i=current.getAndSet(null);if(i!=null)queue.add(i);if(attempt==3){fatal.compareAndSet(null,e);break;}Thread.sleep(250L*(attempt+1));}
   }return null;
  }));for(Future<?> f:jobs)f.get();}finally{ex.shutdownNow();}
  if(cancel.get())throw new IOException("Cancelled");if(fatal.get()!=null)throw fatal.get();if(bytes.get()!=len||!queue.isEmpty())throw new IOException("Incomplete transfer; reselect file to resume");
  double wire=(len-resumed)/1e6/Math.max(.001,(System.nanoTime()-start)/1e9);owner.log.accept(String.format(Locale.US,"Data phase: %.1f MB/s • final integrity check",wire));owner.log.accept(String.format(Locale.US,"Data sent %s: %.1f MB / %.1f MB | %.1f MB/s",fn,len/1e6,len/1e6,wire));
  call(dst,source,key,net,cancel,300000,s->{command(s,4,id,fn,len);requireAck(s);return null;});
  double elapsed=Math.max(.001,(System.nanoTime()-totalStart)/1e9);owner.log.accept(String.format(Locale.US,"Sent and verified %s: %.1f MB / %.1f MB | %.1f MB/s (new data %.1f MB; includes preparation and verification)",fn,len/1e6,len/1e6,(len-resumed)/1e6/elapsed,(len-resumed)/1e6));return true;
 }
}
