import org.bouncycastle.tls.*; import org.bouncycastle.tls.crypto.*; import org.bouncycastle.tls.crypto.impl.jcajce.*; import org.bouncycastle.jce.provider.BouncyCastleProvider; import java.security.SecureRandom;
public class S2{ public static void main(String[] a)throws Exception{
 TlsCrypto c=new JcaTlsCryptoProvider().setProvider(new BouncyCastleProvider()).create(new SecureRandom());
 System.out.println("Jca RC4="+TlsUtils.isSupportedCipherSuite(c,CipherSuite.TLS_RSA_WITH_RC4_128_SHA)+" DES="+TlsUtils.isSupportedCipherSuite(c,CipherSuite.TLS_RSA_WITH_DES_CBC_SHA)+" 3DES="+TlsUtils.isSupportedCipherSuite(c,CipherSuite.TLS_RSA_WITH_3DES_EDE_CBC_SHA));
 TlsCrypto b=new org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto(new SecureRandom());
 System.out.println("Bc  RC4="+TlsUtils.isSupportedCipherSuite(b,CipherSuite.TLS_RSA_WITH_RC4_128_SHA)); }}
