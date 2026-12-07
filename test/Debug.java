import java.io.*;
import java.net.*;
import java.security.*;
import java.security.spec.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.bouncycastle.asn1.x509.Certificate;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import com.ahmed.modemlogin.RawProbe;
import com.ahmed.modemlogin.RawTlsConnector;

public class Debug {
  static String hex(byte[] b){StringBuilder sb=new StringBuilder();for(byte x:b)sb.append(String.format("%02x",x));return sb.toString();}
  static byte[] concat(byte[] a,byte[] b){byte[] r=new byte[a.length+b.length];System.arraycopy(a,0,r,0,a.length);System.arraycopy(b,0,r,a.length,b.length);return r;}
  static byte[] slice(byte[] a,int o,int e){byte[] r=new byte[e-o];System.arraycopy(a,o,r,0,e-o);return r;}
  static byte[] prf(byte[] secret,String label,byte[] seed,int len) throws Exception {
    byte[] ls=concat(label.getBytes("US-ASCII"),seed);
    int half=(secret.length+1)/2;
    byte[] a=pHash("HmacMD5",slice(secret,0,half),ls,len), b=pHash("HmacSHA1",slice(secret,secret.length-half,secret.length),ls,len);
    byte[] o=new byte[len]; for(int i=0;i<len;i++)o[i]=(byte)(a[i]^b[i]); return o;
  }
  static byte[] pHash(String alg,byte[] secret,byte[] seed,int len) throws Exception {
    Mac m=Mac.getInstance(alg); m.init(new SecretKeySpec(secret,alg));
    byte[] out=new byte[len]; int off=0; byte[] a=seed;
    while(off<len){ a=m.doFinal(a); m.update(a); m.update(seed); byte[] blk=m.doFinal();
      for(int i=0;i<blk.length&&off<len;i++) out[off++]=blk[i]; }
    return out;
  }
  public static void main(String[] a) throws Exception {
    int port=Integer.parseInt(a[0]);
    Socket s=new Socket("127.0.0.1",port); s.setSoTimeout(10000);
    InputStream in=s.getInputStream(); OutputStream out=s.getOutputStream();
    byte[] hello=RawProbe.buildHello("192.168.1.1",0x0301,0x0301,false);
    out.write(hello); out.flush();
    byte[] serverRandom=null, certDer=null; int suite=0; boolean done=false;
    while(!done){
      int t=in.read(); if(t<0) throw new IOException("eof");
      int ver=(in.read()<<8)|in.read(); int len=(in.read()<<8)|in.read();
      byte[] body=new byte[len]; int r=0; while(r<len){int n=in.read(body,r,len-r); if(n<0)throw new IOException("eof"); r+=n;}
      if(t!=22) continue;
      int off=0;
      while(off<len){
        int ht=body[off]; int hl=((body[off+1]&0xff)<<16)|((body[off+2]&0xff)<<8)|(body[off+3]&0xff);
        if(ht==2){ int p=off+4+2; serverRandom=slice(body,p,p+32);
          int sidlen=body[p+32]&0xff; suite=((body[p+33+sidlen]&0xff)<<8)|(body[p+34+sidlen]&0xff); }
        else if(ht==11){ int p=off+4; p+=3; int cl=((body[p]&0xff)<<16)|((body[p+1]&0xff)<<8)|(body[p+2]&0xff); p+=3;
          certDer=slice(body,p,p+cl); }
        else if(ht==14){ done=true; }
        off+=4+hl;
      }
    }
    System.out.println("suite=0x"+Integer.toHexString(suite)+" cert="+certDer.length+" bytes");
    Certificate c=Certificate.getInstance(certDer);
    SubjectPublicKeyInfo spki=c.getSubjectPublicKeyInfo();
    org.bouncycastle.asn1.pkcs.RSAPublicKey rk=org.bouncycastle.asn1.pkcs.RSAPublicKey.getInstance(spki.parsePublicKey());
    PublicKey pub=KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(rk.getModulus(),rk.getPublicExponent()));
    byte[] pre=new byte[48]; pre[0]=3; pre[1]=1; new SecureRandom().nextBytes(slice(pre,2,48));
    Cipher enc=Cipher.getInstance("RSA/ECB/PKCS1Padding"); enc.init(Cipher.ENCRYPT_MODE,pub);
    byte[] blob=enc.doFinal(pre);
    KeyStore ks=KeyStore.getInstance("PKCS12"); ks.load(new FileInputStream("srv.p12"),"changeit".toCharArray());
    PrivateKey priv=(PrivateKey)ks.getKey(ks.aliases().nextElement(),"changeit".toCharArray());
    Cipher dec=Cipher.getInstance("RSA/ECB/PKCS1Padding"); dec.init(Cipher.DECRYPT_MODE,priv);
    byte[] back=dec.doFinal(blob);
    System.out.println("A) RSA roundtrip: premaster="+hex(pre).substring(0,16)+".. decrypted="+hex(back).substring(0,16)+".. equal="+java.util.Arrays.equals(pre,back));
    s.close();

    // B) PRF vs BC
    byte[] secret=new byte[48]; for(int i=0;i<48;i++)secret[i]=(byte)i;
    byte[] seed=new byte[64]; for(int i=0;i<64;i++)seed[i]=(byte)(0x40+i);
    byte[] mine=prf(secret,"master secret",seed,48);
    org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto crypto=new org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto();
    org.bouncycastle.tls.crypto.TlsSecret ts=crypto.createSecret(secret);
    byte[] theirs=ts.deriveUsingPRF(1,"master secret",seed,48).extract();
    System.out.println("B) PRF mine  ="+hex(mine));
    System.out.println("B) PRF BC    ="+hex(theirs));
    System.out.println("B) PRF equal ="+java.util.Arrays.equals(mine,theirs));

    // C) full handshake through the real connector
    Socket s2=new Socket("127.0.0.1",port); s2.setSoTimeout(10000);
    try {
      com.ahmed.modemlogin.TlsSession ses=new RawTlsConnector().connect(s2,"192.168.1.1",port,"TLSv1",new String[]{"TLS_RSA_WITH_AES_256_CBC_SHA"},false);
      System.out.println("C) handshake OK "+ses.getProtocol()+" "+ses.getCipherSuite());
    } catch(Exception e){ System.out.println("C) handshake FAILED: "+e); }
    s2.close();
  }
}
