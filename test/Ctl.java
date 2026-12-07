public class Ctl { public static void main(String[] a) throws Exception {
 javax.net.ssl.SSLSocket s=(javax.net.ssl.SSLSocket)javax.net.ssl.SSLContext.getDefault().getSocketFactory().createSocket("127.0.0.1",14443);
 try{s.startHandshake();System.out.println("default OK");}catch(Exception e){System.out.println("default JVM client fails: "+e);} }}
