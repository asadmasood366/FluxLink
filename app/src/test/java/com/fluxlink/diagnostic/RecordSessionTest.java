package com.fluxlink.diagnostic;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class RecordSessionTest {
 @Test public void negotiatedRecordsRoundTrip() throws Exception {
  byte[] secret=new byte[24];new Random(7).nextBytes(secret);
  byte[] big=new byte[FileTransfer.MAX_RECORD],small=new byte[FileTransfer.CHUNK];Random rng=new Random(9);rng.nextBytes(big);rng.nextBytes(small);
  ExecutorService worker=Executors.newSingleThreadExecutor();
  try(ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress())){
   Future<?> receiving=worker.submit(()->{try(Socket socket=server.accept()){
    FileTransfer.Session s=new FileTransfer.Session(socket,secret,false);
    assertArrayEquals(new byte[]{3},s.read());
    byte[] reusable=new byte[FileTransfer.MAX_RECORD+16];
    assertEquals(big.length,s.readInto(reusable));assertArrayEquals(big,Arrays.copyOf(reusable,big.length));
    assertEquals(small.length,s.readInto(reusable));assertArrayEquals(small,Arrays.copyOf(reusable,small.length));
    assertEquals(big.length,s.readInto(reusable));assertArrayEquals(big,Arrays.copyOf(reusable,big.length));
    assertEquals(0,s.readInto(reusable));assertArrayEquals(new byte[]{4},s.read());
    s.write(new byte[]{1},1);s.flush();
   }return null;});
   try(Socket socket=new Socket(InetAddress.getLoopbackAddress(),server.getLocalPort())){
    FileTransfer.Session s=new FileTransfer.Session(socket,secret,true);
    s.write(new byte[]{3},1);s.write(big,big.length);s.write(small,small.length);s.write(big,big.length);s.write(new byte[0],0);s.write(new byte[]{4},1);s.flush();
    assertArrayEquals(new byte[]{1},s.read());
   }
   receiving.get(10,TimeUnit.SECONDS);
  }finally{worker.shutdownNow();}
 }
}
