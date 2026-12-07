import com.ahmed.modemlogin.*; import java.net.*; import javax.net.ssl.*;
public class Dbg { public static void main(String[] a) throws Exception {
  java.util.logging.LogManager.getLogManager().reset();
  BcTlsConnector c=new BcTlsConnector(); int n=0,rc4=0,tls=0; for(String s:c.supportedSuites()){n++; if(s.contains("RC4"))rc4++; if(s.startsWith("TLS_RSA_WITH"))tls++;}
  System.out.println("BC supported suites="+n+" rc4="+rc4+" TLS_RSA_WITH_*="+tls);
  for(String proto: new String[]{"TLSv1","SSLv3"}) { 
   Socket raw=new Socket("127.0.0.1",Integer.parseInt(a[0])); raw.setSoTimeout(5000);
   try{ SSLSocket s=c.connect(raw,"127.0.0.1",Integer.parseInt(a[0]),new String[]{proto},TlsProbe_suites(c)); System.out.println(proto+" OK "+s.getSession().getProtocol()+" "+s.getSession().getCipherSuite()); }
   catch(Exception e){ System.out.println(proto+" FAIL "+e);} }
 }
 static String[] TlsProbe_suites(TlsConnector c){ java.util.List<String> l=new java.util.ArrayList<>(); for(String s:c.supportedSuites()) if(s.contains("_WITH_")&&!s.contains("_NULL_")&&!s.contains("_anon_")) l.add(s); return l.toArray(new String[0]); }
}
