package com.fluxlink.diagnostic;

import android.content.*;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.security.*;
import java.security.spec.*;
import java.util.*;

/** Stable device identity; private signing key stays in Android Keystore. */
final class TrustedPeers {
 private static final String ALIAS="FluxLink.identity.v1";
 final SharedPreferences pins;
 final Context context;
 TrustedPeers(Context context){this.context=context;pins=context.getSharedPreferences("fluxlink_trusted_v1",Context.MODE_PRIVATE);}
 synchronized KeyPair identity()throws Exception{
  KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
  if(!ks.containsAlias(ALIAS)){
   KeyPairGenerator g=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore");
   g.initialize(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY).setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build());
   g.generateKeyPair();
   // A missing identity invalidates previously remembered relationships.
   pins.edit().clear().commit();
   ks.load(null);
  }
  return new KeyPair(ks.getCertificate(ALIAS).getPublicKey(),(PrivateKey)ks.getKey(ALIAS,null));
 }
 static String fingerprint(byte[] pub)throws Exception{return Base64.encodeToString(Nearby.hash(pub),Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);}
 synchronized boolean knows(byte[] pub)throws Exception{return pins.contains(fingerprint(pub));}
 synchronized void remember(byte[] pub,String name)throws Exception{if(!pins.edit().putString(fingerprint(pub),Nearby.clean(name)).commit())throw new java.io.IOException("Unable to remember device");}
 synchronized Map<String,String> list(){Map<String,String> result=new TreeMap<>();for(Map.Entry<String,?> e:pins.getAll().entrySet())if(e.getValue() instanceof String)result.put(e.getKey(),(String)e.getValue());return result;}
 synchronized void forget(String id){pins.edit().remove(id).commit();}
 synchronized void forgetAll(){pins.edit().clear().commit();}
 static byte[] sign(PrivateKey key,byte[] transcript,boolean sender,boolean known)throws Exception{
  Signature s=Signature.getInstance("SHA256withECDSA");s.initSign(key);s.update(transcript);s.update((byte)(sender?1:2));s.update((byte)(known?1:0));return s.sign();
 }
 static boolean verify(byte[] publicKey,byte[] transcript,boolean sender,boolean known,byte[] signature)throws Exception{
  PublicKey pub=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(publicKey));
  Signature s=Signature.getInstance("SHA256withECDSA");s.initVerify(pub);s.update(transcript);s.update((byte)(sender?1:2));s.update((byte)(known?1:0));return s.verify(signature);
 }
}
