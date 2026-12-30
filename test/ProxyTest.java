import com.ahmed.modemlogin.*;
import java.io.*; import java.net.*; import java.util.*;
/** args: upstreamPort mode(bc|platform|both). Fetches a series of paths through the proxy and prints results. */
public class ProxyTest {
  static int port;
    static String authSecret;
  static String get(String method, String path, String body) throws Exception {
    HttpURLConnection c=(HttpURLConnection)new URL("http://127.0.0.1:"+port+path).openConnection();
        if (authSecret != null) c.setRequestProperty(LegacyTlsProxy.AUTH_HEADER, authSecret);
    c.setInstanceFollowRedirects(false); c.setRequestMethod(method);
    if(body!=null){c.setDoOutput(true); c.getOutputStream().write(body.getBytes());}
    int code=c.getResponseCode(); StringBuilder sb=new StringBuilder();
    sb.append(method+" "+path+" -> "+code);
    if(c.getHeaderField("Location")!=null) sb.append(" LOCATION="+c.getHeaderField("Location"));
    List<String> sc=c.getHeaderFields().get("Set-Cookie"); if(sc!=null) sb.append(" Set-Cookie="+sc);
    InputStream in=code<400?c.getInputStream():c.getErrorStream(); String b=new String(in.readAllBytes()).trim();
    sb.append("\n    body: "+(b.isEmpty()?"(empty)":b)); return sb.toString();
  }
  public static void main(String[] a) throws Exception {
    int up=Integer.parseInt(a[0]); String mode=a[1];
    List<TlsConnector> cs=new ArrayList<>();
    if(mode.equals("app")) cs.add(new RawTlsConnector());
    if(!mode.equals("platform")) cs.add(new BcTlsConnector());
    if(!mode.equals("bc")) cs.add(new PlatformTlsConnector());
    final List<Integer> errs=new ArrayList<>();
    LegacyTlsProxy p=new LegacyTlsProxy("127.0.0.1",up,1,cs,k->{errs.add(k);System.out.println("   [listener error kind="+k+"]");});
    port=p.start(); authSecret = p.authSecret();
    String[][] reqs={{"GET","/index.html"},{"GET","/r1"},{"GET","/httpredir"},{"GET","/abs"},{"GET","/app.js"},{"GET","/chunkgz"},{"POST","/post"},{"GET","/307"},{"GET","/loop1"},{"GET","/offsite"}};
    for(String[] r:reqs){ try{ System.out.println(get(r[0],r[1],r[0].equals("POST")?"user=x&k=v":null)); }catch(Exception e){System.out.println(r[1]+" EXC "+e);} }
    TlsProbe.Selection s=p.getSelection();
    if(s!=null) System.out.println("selected: "+s.connector.name()+" / "+s.protocol+" / "+s.negotiatedSuite+" mode="+(s.bare?"no-ext":"normal"));
    System.out.println("--- diagnose():\n"+p.diagnose());
    p.stop();
  }
}
