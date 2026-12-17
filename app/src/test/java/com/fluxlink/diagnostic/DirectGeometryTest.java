package com.fluxlink.diagnostic;
import org.junit.Test;
import static org.junit.Assert.*;
public class DirectGeometryTest {
 @Test public void geometryRemainsVersioned(){
  int old=32*1024*1024, wide=64*1024*1024;
  assertEquals(4096,DirectFiles.partsFor(DirectFiles.MAX,old));
  assertEquals(2048,DirectFiles.partsFor(DirectFiles.MAX,wide));
  assertEquals(3,DirectFiles.partsFor(64L*1024*1024+1,old));
  assertEquals(2,DirectFiles.partsFor(64L*1024*1024+1,wide));
  assertEquals(1,DirectFiles.lengthFor(64L*1024*1024+1,2,old));
  assertEquals(1,DirectFiles.lengthFor(64L*1024*1024+1,1,wide));
  assertNotEquals(DirectFiles.CMD,DirectFiles.CMD64);
 }
}
