package com.fluxlink.diagnostic;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import javax.crypto.*;
import javax.crypto.spec.*;

final class FileTransfer {
 static final int PORT=47632, MAGIC=0x464c4632, CHUNK=256*1024, MAX_RECORD=1024*1024;
 static final SecureRandom RANDOM=new SecureRandom();
 final ContentResolver resolver;
 final Consumer<String> log;
 ParallelFiles parallel; DirectFiles direct, direct64;
 static final int MAX_DATA_LANES=24, MAX_INCOMING=26;
 volatile int receiveBuffer=0;
 final ExecutorService workers=Executors.newFixedThreadPool(MAX_INCOMING+2);
 final Set<Socket> sockets=Collections.newSetFromMap(new ConcurrentHashMap<Socket,Boolean>());
 final Set<Socket> outgoing=Collections.newSetFromMap(new ConcurrentHashMap<Socket,Boolean>());
 volatile ServerSocket listener;
 volatile byte[] secret;
 volatile Runnable endSession; final java.util.concurrent.atomic.AtomicInteger incoming=new java.util.concurrent.atomic.AtomicInteger();
 static final String END_SESSION="FluxLink-session-end-v6";
 FileTransfer(ContentResolver resolver,Consumer<String> log){this.resolver=resolver;this.log=log;}
 static byte[] random(int n){byte[] b=new byte[n];RANDOM.nextBytes(b);return b;}
 static String encode(byte[] b){return Base64.encodeToString(b,Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);}
 static byte[] decode(String s){byte[] b=Base64.decode(s.trim(),Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);if(b.length!=24)throw new IllegalArgumentException("Enter the receiver's complete pairing code");return b;}
 synchronized String start() throws IOException {
  if(listener!=null)return encode(secret);
  byte[] key=random(24);
  ServerSocket ss=new ServerSocket();ss.setReuseAddress(true);if(receiveBuffer>0)ss.setReceiveBufferSize(receiveBuffer);ss.bind(new InetSocketAddress(PORT));secret=key;listener=ss;
  Thread t=new Thread(()->{try{while(!ss.isClosed()){Socket s=ss.accept();if(sockets.size()-outgoing.size()>=MAX_INCOMING){s.close();continue;}sockets.add(s);workers.execute(()->receive(s,key));}}catch(Exception e){if(!ss.isClosed())log.accept("File listener: "+e.getMessage());}},"flux-file-listener");
  t.setDaemon(true);t.start();return encode(key);
 }
 synchronized void stop(){try{if(listener!=null)listener.close();}catch(IOException ignored){}listener=null;secret=null;for(Socket s:sockets)try{s.close();}catch(IOException ignored){}}
 synchronized void stopReceiving(){try{if(listener!=null)listener.close();}catch(IOException ignored){}listener=null;secret=null;for(Socket s:sockets)if(!outgoing.contains(s))try{s.close();}catch(IOException ignored){}}
 void cancelSending(){for(Socket s:outgoing)try{s.close();}catch(IOException ignored){}}
 void close(){stop();cancelSending();workers.shutdownNow();}
 static final class Session {
  final DataInputStream in;final DataOutputStream out;final SecretKeySpec key;final Cipher encrypt,decrypt;final int writeDirection,readDirection;byte[] cipherOut=new byte[CHUNK+16],cipherIn=new byte[CHUNK+16];final byte[] writeNonce=new byte[12],readNonce=new byte[12];long written=0,read=0;
  Session(Socket s,byte[] secret,boolean sender)throws Exception {
   s.setSoTimeout(30000);s.setTcpNoDelay(true);in=new DataInputStream(new BufferedInputStream(s.getInputStream(),CHUNK));out=new DataOutputStream(new BufferedOutputStream(s.getOutputStream(),CHUNK));
   byte[] challenge=new byte[32];
   if(sender){if(in.readInt()!=MAGIC)throw new IOException("Incompatible file receiver");in.readFully(challenge);}else{RANDOM.nextBytes(challenge);out.writeInt(MAGIC);out.write(challenge);out.flush();}
   byte[] senderSalt=new byte[32];if(sender){RANDOM.nextBytes(senderSalt);out.write(senderSalt);out.flush();}else in.readFully(senderSalt);
   Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret,"HmacSHA256"));mac.update("FluxLink file session v2".getBytes(StandardCharsets.UTF_8));mac.update(challenge);key=new SecretKeySpec(mac.doFinal(senderSalt),"AES");
   writeDirection=sender?1:2;readDirection=sender?2:1;encrypt=Cipher.getInstance("AES/GCM/NoPadding");decrypt=Cipher.getInstance("AES/GCM/NoPadding");
  }
  byte[] transform(int mode,int direction,long seq,byte[] data,int length)throws Exception {
   Cipher c=mode==Cipher.ENCRYPT_MODE?encrypt:decrypt;byte[] nonce=mode==Cipher.ENCRYPT_MODE?writeNonce:readNonce;ByteBuffer.wrap(nonce).putInt(direction).putLong(seq);c.init(mode,key,new GCMParameterSpec(128,nonce));return c.doFinal(data,0,length);
  }
  void write(byte[] b,int n)throws Exception {if(n<0||n>MAX_RECORD||n>b.length)throw new IOException("Record too large");if(cipherOut.length<n+16)cipherOut=new byte[n+16];ByteBuffer.wrap(writeNonce).putInt(writeDirection).putLong(written++);encrypt.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,writeNonce));int length=encrypt.doFinal(b,0,n,cipherOut,0);out.writeInt(length);out.write(cipherOut,0,length);}
  byte[] read()throws Exception {int n=in.readInt();if(n<16||n>CHUNK+16)throw new IOException("Invalid record length");in.readFully(cipherIn,0,n);return transform(Cipher.DECRYPT_MODE,readDirection,read++,cipherIn,n);}
  // Direct-engine data only: authenticate the entire record before exposing plaintext.
  int readInto(byte[] plain)throws Exception {
   int n=in.readInt();if(n<16||n>MAX_RECORD+16||n-16>plain.length)throw new IOException("Invalid record length");
   if(cipherIn.length<n)cipherIn=new byte[n];
   in.readFully(cipherIn,0,n);
   ByteBuffer.wrap(readNonce).putInt(readDirection).putLong(read++);
   decrypt.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,readNonce));
   return decrypt.doFinal(cipherIn,0,n,plain,0);
  }
  void flush()throws IOException{out.flush();}
 }
 static String safeName(String n){String clean=n.replaceAll("[\\\\/\\p{Cntrl}]","_").trim();if(clean.isEmpty()||clean.equals(".")||clean.equals(".."))clean="received-file";if(clean.length()>180)clean=clean.substring(0,180);return clean;}
 static byte[] header(String name,long size)throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(b);d.writeUTF(safeName(name));d.writeLong(size);d.flush();return b.toByteArray();}
 void receive(Socket socket,byte[] key){
  Uri pending=null;boolean published=false,ended=false;incoming.incrementAndGet();
  try(Socket s=socket){
   Session session=new Session(s,key,false);
   byte[] h=session.read();DataInputStream d=new DataInputStream(new ByteArrayInputStream(h));String name=safeName(d.readUTF());long expected=d.readLong();if(expected==-4&&name.equals(DirectFiles.CMD64)&&d.available()==0&&direct64!=null){direct64.receive(session);return;}if(expected==-4&&name.equals(DirectFiles.CMD)&&d.available()==0&&direct!=null){direct.receive(session);return;}if(expected==-3&&name.equals(ParallelFiles.CMD)&&d.available()==0&&parallel!=null){parallel.receive(session);return;}if(expected==-2&&name.equals(END_SESSION)&&d.available()==0){session.write(new byte[]{1},1);session.flush();ended=true;return;}if(expected< -1||d.available()!=0)throw new IOException("Invalid file metadata");
   ContentValues cv=new ContentValues();cv.put(MediaStore.MediaColumns.DISPLAY_NAME,name);cv.put(MediaStore.MediaColumns.MIME_TYPE,"application/octet-stream");cv.put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/FluxLink");cv.put(MediaStore.MediaColumns.IS_PENDING,1);
   pending=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,cv);if(pending==null)throw new IOException("Unable to create Downloads file");
   long count=0,start=System.nanoTime(),last=start;MessageDigest sha=MessageDigest.getInstance("SHA-256");
   try(OutputStream raw=resolver.openOutputStream(pending,"w")){
    if(raw==null)throw new IOException("Unable to write file");
    try(BufferedOutputStream out=new BufferedOutputStream(raw,CHUNK)){
     session.write(new byte[]{1},1);session.flush();
     for(;;){byte[] b=session.read();if(b.length==0)break;count+=b.length;if(expected>=0&&count>expected)throw new IOException("File exceeds declared size");out.write(b);sha.update(b);long now=System.nanoTime();if(now-last>1_000_000_000L){log.accept(progress("Receiving "+name,count,expected,start));last=now;}}
    }
   }
   byte[] digest=session.read();if((expected>=0&&count!=expected)||!MessageDigest.isEqual(sha.digest(),digest))throw new IOException("File integrity check failed");
   ContentValues done=new ContentValues();done.put(MediaStore.MediaColumns.IS_PENDING,0);if(resolver.update(pending,done,null,null)!=1)throw new IOException("Could not publish file");published=true;
   session.write(new byte[]{1},1);session.flush();log.accept(progress("Saved Downloads/FluxLink/"+name,count,expected,start));
  }catch(Exception e){if(!(e instanceof EOFException&&pending==null))log.accept("File receive failed: "+e.getClass().getSimpleName()+": "+e.getMessage());}
  finally{if(pending!=null&&!published)try{resolver.delete(pending,null,null);}catch(Exception ignored){}sockets.remove(socket);incoming.decrementAndGet();if(ended&&endSession!=null)endSession.run();}
 }
 void finishSession(String dst,byte[] key,android.net.Network network)throws Exception{
  try(Socket s=network.getSocketFactory().createSocket()){
   s.connect(new InetSocketAddress(dst,PORT),3500);Session session=new Session(s,key,true);s.setSoTimeout(4000);
   byte[] h=header(END_SESSION,-2);session.write(h,h.length);session.flush();
   if(!Arrays.equals(session.read(),new byte[]{1}))throw new IOException("Hotspot close not acknowledged");
  }
 }
 static String progress(String label,long count,long expected,long start){double secs=Math.max(.001,(System.nanoTime()-start)/1e9);return String.format(Locale.US,"%s: %.1f MB%s | %.1f MB/s",label,count/1e6,expected>=0?String.format(Locale.US," / %.1f MB",expected/1e6):"",count/1e6/secs);}
 void send(Uri uri,String dst,String source,byte[] key)throws Exception{send(uri,dst,source,key,null);}
 void send(Uri uri,String dst,String source,byte[] key,android.net.Network network)throws Exception{send(uri,dst,source,key,network,new java.util.concurrent.atomic.AtomicBoolean());}
 void send(Uri uri,String dst,String source,byte[] key,android.net.Network network,java.util.concurrent.atomic.AtomicBoolean cancelled)throws Exception{
  String name="received-file";long size=-1;
  try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){if(c!=null&&c.moveToFirst()){if(!c.isNull(0))name=c.getString(0);if(!c.isNull(1))size=c.getLong(1);}}
  try(Socket s=network==null?new Socket():network.getSocketFactory().createSocket()){
   sockets.add(s);outgoing.add(s);
   try{if(cancelled.get())throw new IOException("Cancelled");
    if(network==null&&!source.isEmpty())s.bind(new InetSocketAddress(source,0));s.setSendBufferSize(1024*1024);s.connect(new InetSocketAddress(dst,PORT),5000);
    Session session=new Session(s,key,true);byte[] h=header(name,size);session.write(h,h.length);session.flush();if(!Arrays.equals(session.read(),new byte[]{1}))throw new IOException("Receiver refused file");
    long count=0,start=System.nanoTime(),last=start;byte[] b=new byte[CHUNK];MessageDigest sha=MessageDigest.getInstance("SHA-256");
    try(InputStream in=resolver.openInputStream(uri)){if(in==null)throw new IOException("File unavailable");int n;while((n=in.read(b))!=-1){if(cancelled.get())throw new IOException("Cancelled");if(n==0)continue;session.write(b,n);sha.update(b,0,n);count+=n;long now=System.nanoTime();if(now-last>1_000_000_000L){log.accept(progress("Sending "+name,count,size,start));last=now;}}}
    if(size>=0&&count!=size)throw new IOException("Source size changed");
    session.write(new byte[0],0);byte[] digest=sha.digest();session.write(digest,digest.length);session.flush();log.accept(progress("Data sent "+name,count,size,start));if(!Arrays.equals(session.read(),new byte[]{1}))throw new IOException("Receiver did not confirm");
    log.accept(progress("Sent and verified "+name,count,size,start));
   }finally{sockets.remove(s);outgoing.remove(s);}
  }
 }
}
