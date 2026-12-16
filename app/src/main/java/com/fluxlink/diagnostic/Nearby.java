package com.fluxlink.diagnostic;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.security.*;
import java.security.spec.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import javax.crypto.*;
import javax.crypto.spec.*;

final class Nearby {
 static final int UDP=47633, TCP=47634, MAGIC=0x464c5034;
 static final String QUERY="FLUXLINK_FIND_4", REPLY="FLUXLINK_HERE_4";
 interface CapabilityPayload {byte[] get(int capabilities)throws Exception;}
 interface Payload {byte[] get()throws Exception;}
 interface Approval {int ask(String name,String code)throws Exception;}
 static final class Peer {final String name,ip;Peer(String n,String i){name=n;ip=i;}}
 final String name;final Supplier<byte[]> secret;final Approval approval;final Consumer<String> log;final TrustedPeers trust;
 final ExecutorService threads=Executors.newCachedThreadPool();
 volatile DatagramSocket udp;volatile ServerSocket tcp;
 final Set<Socket> sockets=Collections.newSetFromMap(new ConcurrentHashMap<Socket,Boolean>());
 final java.util.concurrent.atomic.AtomicBoolean pairing=new java.util.concurrent.atomic.AtomicBoolean();
 Nearby(String name,Supplier<byte[]> secret,Approval approval,Consumer<String> log,TrustedPeers trust){this.name=name;this.secret=secret;this.approval=approval;this.log=log;this.trust=trust;}
 synchronized void start()throws IOException{
  if(tcp!=null)return;
  DatagramSocket u=new DatagramSocket(null);ServerSocket t=new ServerSocket();
  try{u.setReuseAddress(true);u.bind(new InetSocketAddress(UDP));t.setReuseAddress(true);t.bind(new InetSocketAddress(TCP));}catch(IOException e){u.close();t.close();throw e;}
  udp=u;tcp=t;
  threads.submit(()->{byte[] buf=new byte[1024];while(!u.isClosed())try{
   DatagramPacket p=new DatagramPacket(buf,buf.length);u.receive(p);String q=new String(p.getData(),0,p.getLength(),StandardCharsets.UTF_8);
   if(q.equals(QUERY)&&secret.get()!=null){byte[] b=(REPLY+"\n"+name).getBytes(StandardCharsets.UTF_8);u.send(new DatagramPacket(b,b.length,p.getAddress(),p.getPort()));}
  }catch(IOException e){if(!u.isClosed())log.accept("Discovery: "+e.getMessage());}});
  threads.submit(()->{while(!t.isClosed())try{Socket s=t.accept();if(!pairing.compareAndSet(false,true)){s.close();continue;}sockets.add(s);threads.submit(()->{try(Socket c=s){byte[] k=secret.get();if(k!=null)exchange(c,false,name,k,approval,trust);}catch(Exception e){log.accept("Pairing: "+e.getMessage());}finally{sockets.remove(s);pairing.set(false);}});}catch(IOException e){if(!t.isClosed())log.accept("Pairing listener: "+e.getMessage());}});
 }
 synchronized void stop(){if(udp!=null)udp.close();try{if(tcp!=null)tcp.close();}catch(IOException ignored){}udp=null;tcp=null;for(Socket s:sockets)try{s.close();}catch(IOException ignored){}}
 void close(){stop();threads.shutdownNow();}
 static boolean localInterface(NetworkInterface ni){String n=ni.getName();return n.startsWith("wlan")||n.startsWith("swlan")||n.startsWith("ap")||n.startsWith("p2p")||n.startsWith("eth")||n.startsWith("en");}
 static List<String> addresses(){List<String> a=new ArrayList<>();try{for(NetworkInterface ni:Collections.list(NetworkInterface.getNetworkInterfaces()))if(ni.isUp()&&!ni.isLoopback()&&localInterface(ni))for(InetAddress ip:Collections.list(ni.getInetAddresses()))if(ip instanceof Inet4Address&&!ip.isLoopbackAddress())a.add(ip.getHostAddress());}catch(Exception ignored){}return a;}
 static List<Peer> discover(Collection<String> extra)throws Exception {
  LinkedHashSet<InetAddress> targets=new LinkedHashSet<>();targets.add(InetAddress.getByName("255.255.255.255"));
  for(NetworkInterface ni:Collections.list(NetworkInterface.getNetworkInterfaces()))if(ni.isUp()&&!ni.isLoopback()&&localInterface(ni))for(InterfaceAddress ia:ni.getInterfaceAddresses())if(ia.getBroadcast()!=null)targets.add(ia.getBroadcast());
  for(String ip:extra)try{targets.add(InetAddress.getByName(ip));}catch(Exception ignored){}
  Map<String,Peer> found=new LinkedHashMap<>();Set<String> own=new HashSet<>(addresses());
  try(DatagramSocket s=new DatagramSocket()){s.setBroadcast(true);s.setSoTimeout(300);byte[] q=QUERY.getBytes(StandardCharsets.UTF_8);long end=System.nanoTime()+2_500_000_000L,next=0;
   while(System.nanoTime()<end){if(System.nanoTime()>=next){for(InetAddress target:targets)try{s.send(new DatagramPacket(q,q.length,target,UDP));}catch(IOException ignored){}next=System.nanoTime()+800_000_000L;}
    try{byte[] b=new byte[1024];DatagramPacket p=new DatagramPacket(b,b.length);s.receive(p);String v=new String(b,0,p.getLength(),StandardCharsets.UTF_8);String ip=p.getAddress().getHostAddress();if(v.startsWith(REPLY+"\n")&&!own.contains(ip))found.put(ip,new Peer(clean(v.substring(REPLY.length()+1)),ip));}catch(SocketTimeoutException ignored){}
   }
  }return new ArrayList<>(found.values());
 }
 static String clean(String n){String v=n.replaceAll("[\\p{Cntrl}]"," ").trim();return v.isEmpty()?"FluxLink device":v.substring(0,Math.min(60,v.length()));}
 static byte[] hash(byte[]... values)throws Exception{MessageDigest d=MessageDigest.getInstance("SHA-256");for(byte[] v:values)d.update(v);return d.digest();}
 static byte[] hmac(byte[] key,String label,byte[] transcript)throws Exception{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(key,"HmacSHA256"));m.update(label.getBytes(StandardCharsets.UTF_8));return m.doFinal(transcript);}
 static byte[] read(DataInputStream in,int n)throws IOException{byte[] b=new byte[n];in.readFully(b);return b;}
 static void blob(DataOutputStream out,byte[] b)throws IOException{out.writeInt(b.length);out.write(b);}
 static byte[] blob(DataInputStream in)throws IOException{int n=in.readInt();if(n<1||n>256)throw new IOException("Invalid pairing data");return read(in,n);}
 static byte[] exchange(Socket s,boolean sender,String name,byte[] secret,Approval approval,TrustedPeers trust)throws Exception{
  s.setSoTimeout(70000);return exchangeExtended(s.getInputStream(),s.getOutputStream(),sender,name,()->secret,approval,24,0,null,trust);
 }
 static byte[] exchangeExtended(InputStream input,OutputStream output,boolean sender,String name,Payload payload,Approval approval,int length,int capabilities,CapabilityPayload extended,TrustedPeers trust)throws Exception{
  return exchangeExtended(input,output,sender,name,payload,approval,length,capabilities,extended,trust,x->{});
 }
 static byte[] exchangeExtended(InputStream input,OutputStream output,boolean sender,String name,Payload payload,Approval approval,int length,int capabilities,CapabilityPayload extended,TrustedPeers trust,Consumer<String> trace)throws Exception{
  DataInputStream in=new DataInputStream(new BufferedInputStream(input,4096));DataOutputStream out=new DataOutputStream(new BufferedOutputStream(output,4096));String stage="protocol greeting";
  try{
  boolean bluetooth=length==2048;int magic=bluetooth?MAGIC+5:MAGIC+2;String mine=clean(name);out.writeInt(magic);out.writeUTF(mine);out.flush();if(in.readInt()!=magic)throw new IOException("Update FluxLink on both devices for trusted pairing");String other=clean(in.readUTF());trace.accept("Protocol greeting accepted");
  stage="device identity";KeyPair identity=trust.identity();byte[] identityPub=identity.getPublic().getEncoded();
  KeyPairGenerator generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp256r1"));KeyPair keys=generator.generateKeyPair();byte[] pub=keys.getPublic().getEncoded(),nonce=FileTransfer.random(32);
  stage="key exchange";byte[] commitment=hash(pub,nonce,identityPub);out.write(commitment);out.flush();byte[] remoteCommit=read(in,32);
  blob(out,pub);out.write(nonce);blob(out,identityPub);out.flush();byte[] remotePub=blob(in),remoteNonce=read(in,32),remoteIdentity=blob(in);
  if(!MessageDigest.isEqual(remoteCommit,hash(remotePub,remoteNonce,remoteIdentity)))throw new SecurityException("Pairing commitment mismatch");
  PublicKey remote=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(remotePub));KeyAgreement ka=KeyAgreement.getInstance("ECDH");ka.init(keys.getPrivate());ka.doPhase(remote,true);
  byte[] namesA=mine.getBytes(StandardCharsets.UTF_8),namesB=other.getBytes(StandardCharsets.UTF_8);
  byte[] transcript=sender?hash(commitment,remoteCommit,pub,remotePub,nonce,remoteNonce,identityPub,remoteIdentity,hash(namesA),hash(namesB)):hash(remoteCommit,commitment,remotePub,pub,remoteNonce,nonce,remoteIdentity,identityPub,hash(namesB),hash(namesA));
  byte[] key=hmac(ka.generateSecret(),"FluxLink pairing v10",transcript),sas=hmac(key,"compare",transcript);
  stage="identity authentication";boolean known=trust.knows(remoteIdentity);
  out.writeBoolean(known);blob(out,TrustedPeers.sign(identity.getPrivate(),transcript,sender,known));out.flush();
  boolean remoteKnown=in.readBoolean();byte[] signature=blob(in);
  if(!TrustedPeers.verify(remoteIdentity,transcript,!sender,remoteKnown,signature))throw new SecurityException("Device identity proof failed");
  boolean trusted=known&&remoteKnown;trace.accept(trusted?"Mutual trusted identity verified":"Identity proof verified; approval required");
  long digits=(ByteBuffer.wrap(sas).getInt()&0xffffffffL)%100000000L;String code=String.format(Locale.US,"%04d %04d",digits/10000,digits%10000);
  stage="pairing approval";int choice=trusted?2:approval.ask(other,code);
  if(choice!=1&&choice!=2)throw new IOException("Pairing declined");
  byte[] decision={(byte)choice};out.write(decision);out.write(hmac(key,sender?"sender approval":"receiver approval",hash(transcript,decision)));out.flush();
  byte[] peerDecision=read(in,1),peerTag=read(in,32);
  if((peerDecision[0]!=1&&peerDecision[0]!=2)||!MessageDigest.isEqual(peerTag,hmac(key,sender?"receiver approval":"sender approval",hash(transcript,peerDecision))))throw new SecurityException("Pairing approval failed");
  trace.accept("Both pairing approvals verified");stage="Wi-Fi capability exchange";int remoteCaps=0;
  if(length==2048){if(sender){byte[] cap=ByteBuffer.allocate(4).putInt(capabilities).array();out.write(cap);out.write(hmac(key,"hotspot capability",hash(transcript,cap)));out.flush();}else{byte[] cap=read(in,4),tag=read(in,32);if(!MessageDigest.isEqual(tag,hmac(key,"hotspot capability",hash(transcript,cap))))throw new SecurityException("Capability authentication failed");remoteCaps=ByteBuffer.wrap(cap).getInt();}}
  stage="encrypted connection details";Cipher c=Cipher.getInstance("AES/GCM/NoPadding");byte[] iv=new byte[12];c.init(sender?Cipher.DECRYPT_MODE:Cipher.ENCRYPT_MODE,new SecretKeySpec(hmac(key,"transfer secret",transcript),"AES"),new GCMParameterSpec(128,iv));c.updateAAD(transcript);
  byte[] result=null;
  if(sender){
   stage="waiting for encrypted connection details";trace.accept("Waiting for receiver connection details");
   int count=bluetooth?in.readInt():length+16;if(count<17||count>length+16)throw new IOException("Invalid encrypted payload size");
   result=c.doFinal(read(in,count));if(bluetooth?result.length<1||result.length>length:result.length!=length)throw new IOException("Invalid pairing payload");
   trace.accept("Encrypted connection details received and authenticated");
   stage="connection details acknowledgement";out.write(hmac(key,"payload received",transcript));out.flush();
   if(!MessageDigest.isEqual(read(in,32),hmac(key,"payload complete",transcript)))throw new IOException("Pairing incomplete");
   // The receiver already authenticated our receipt. No extra acknowledgement is necessary.
  }else{
   stage="receiver preparing connection details";trace.accept("Preparing receiver connection details");
   byte[] data=extended!=null?extended.get(remoteCaps):payload.get();if(data==null||(bluetooth?data.length<1||data.length>length:data.length!=length))throw new IOException("Invalid pairing payload");
   stage="sending encrypted connection details";byte[] encrypted=c.doFinal(data);if(bluetooth)out.writeInt(encrypted.length);out.write(encrypted);out.flush();trace.accept("Encrypted connection details sent");
   stage="waiting for sender acknowledgement";if(!MessageDigest.isEqual(read(in,32),hmac(key,"payload received",transcript)))throw new IOException("Pairing incomplete");
   out.write(hmac(key,"payload complete",transcript));out.flush();
   if(bluetooth){
    // Receipt was authenticated above. Keep the socket alive until the sender has read
    // our completion and closes it; a transport close now is normal, not a pairing failure.
    stage="waiting for sender disconnect";try{in.read();}catch(IOException expectedClose){}
   }
  }
  trace.accept("Connection-details exchange completed");
  stage="save trusted identity";if(choice==2&&peerDecision[0]==2)trust.remember(remoteIdentity,other);
  return result;
  }catch(Exception e){throw new IOException(stage+": "+describe(e),e);}
 }
 static String describe(Throwable e){StringBuilder s=new StringBuilder();for(int i=0;e!=null&&i<4;i++,e=e.getCause()){if(i>0)s.append(" / ");s.append(e.getClass().getSimpleName());String m=e.getMessage();if(m!=null&&!m.trim().isEmpty())s.append(": ").append(m);}return s.toString();}
 byte[] pair(String ip,Approval ask)throws Exception{try(Socket s=new Socket()){sockets.add(s);try{s.connect(new InetSocketAddress(ip,TCP),5000);return exchange(s,true,name,null,ask,trust);}finally{sockets.remove(s);}}}
}
