import javax.net.ssl.*; import java.io.*; import java.security.KeyStore; import java.nio.charset.StandardCharsets; import java.util.zip.*;
/** Mock modem: args = port protocol suite. Accepts ONLY that protocol and cipher suite. */
public class LegacyServer { 
  static int PORT;
  static boolean DUMP = System.getProperty("dump.headers") != null;
  /** PackTest only: send the modem's own validators, answer 304 only when the tag still matches, and
   *  let the test change a file's bytes or make a file disappear mid-session. */
  static boolean PACKSRV = Boolean.getBoolean("pack.server");
  static volatile boolean V2, GONE, SHARED;
  /** StalePageTest only: GET / is the dashboard while a session is live, the login page otherwise. */
  static boolean SESS = Boolean.getBoolean("session.pages");
  static volatile boolean LOGGED;
  /** His firmware: the page behind the login carries a password field, and the session is keyed on a
   *  cookie, so a request with the cookie gets the dashboard and one without gets the login page. */
  static boolean HOSTILE = Boolean.getBoolean("hostile.dashboard");
  /** His firmware as the 3.8 and 3.9 logs read it: the login page hands out _TESTCOOKIESUPPORT and
   *  SID, and a login POST whose token was read with no session cookie is refused however right the
   *  credentials are. ClickFirstTest runs the mock with -Dtoken.session=true. */
  static boolean TOKSESSION = Boolean.getBoolean("token.session");
  /** The hard case, and the one a fresh install or a page from the pack without a session hits: the
   *  login page hands out nothing and only a POST does. ClickFirstTest runs it too, because a click
   *  refused once and then landing is the shape that has to keep working. */
  static boolean SESSONLYPOST = Boolean.getBoolean("token.session.post");
  static volatile boolean lastTokenSessionless;
  static volatile int sessCounter;
  static volatile String lastRootCookie = "";
  static volatile int rootCount;
  static java.util.List<String> HEADERS = new java.util.ArrayList<String>();
    /** The page behind the login: no password field, and it only makes sense with a live session. */
    static String dashboardPage(){ StringBuilder b=new StringBuilder(
        "<html><head><title>ZTE</title></head><body><div id=\"main\">WELCOME DASHBOARD</div>");
      for(int i=0;i<120;i++) b.append("<div class=\"row\">interface ").append(i).append("</div>");
      if(HOSTILE) b.append("<form id=\"relogin\" method=\"post\" action=\"/\"><input name=\"Frm_Username\">"
          + "<input type=\"password\" name=\"Frm_Password\" id=\"Frm_Password\"></form>");
      b.append("</body></html>"); return b.toString(); }

    /** The login page this firmware serves, with its token field and its own token script. */
    static boolean FIRST_REFUSED;

    /** This firmware's token: eight digits inside an XML element, 57 bytes in all, exactly like his. */
    static final String TOKEN = "69599146";

    /** The message this firmware shows on a refused login. Visible text, so the app's log can carry it. */
    static final String LOGIN_MSG = "LOGIN FAILED: wrong user name or password";

    /** The login page this firmware serves: decoy password in the form, the token input outside it. */
    static String loginPage() {
        StringBuilder b=new StringBuilder("<html><head><link rel=\"stylesheet\" href=\"/css/a.css\">");
        for(int i=1;i<=6;i++) b.append("<script src=\"/js/a").append(i).append(".js\"></script>");
        for(int i=1;i<=13;i++) b.append("<img src=\"/img/a").append(i).append(".gif\">");
        b.append("</head><body><div id=\"msg\">").append(LOGIN_MSG).append("</div>")
            .append("<form id=\"loginForm\" method=\"get\" action=\"/\">")
            .append("<input name=\"Frm_Username\" id=\"Frm_Username\">")
            .append("<input type=\"password\" name=\"Frm_Password\" id=\"Frm_Password\">")
            .append("<input type=\"password\" name=\"FakePasPassword\" id=\"FakePasPassword\">")
            .append("<input type=\"submit\" value=\"Login\"></form>")
            .append("<input type=\"hidden\" name=\"Frm_Logintoken\" id=\"Frm_Logintoken\" value=\"\">")
            .append("<script src=\"/function_module/login_module/login_page/logintoken_lua.lua\"></script></body></html>");
        return b.toString();
    }

    /** True when the request carries a session cookie of this mock's: SID (the login page) or
     *  SESSID (what a refusal hands out), the same pair his firmware uses. */
    static boolean hasSession(String cookie) {
        return cookie.indexOf("SID=") >= 0 || cookie.indexOf("TOKSESS=") >= 0;
    }

    /** One field of a form body, or null. */
    static String field(String body, String name) {
        for (String part : body.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(name)) return part.substring(eq + 1);
        }
        return null;
    }

  public static void main(String[] a) throws Exception {
  PORT=Integer.parseInt(a[0]);
  KeyStore ks=KeyStore.getInstance("PKCS12"); ks.load(new FileInputStream("srv.p12"),"changeit".toCharArray());
  KeyManagerFactory kmf=KeyManagerFactory.getInstance("SunX509"); kmf.init(ks,"changeit".toCharArray());
  SSLContext c=SSLContext.getInstance("TLS"); c.init(kmf.getKeyManagers(),null,null);
  SSLServerSocket ss=(SSLServerSocket)c.getServerSocketFactory().createServerSocket(PORT);
  ss.setEnabledProtocols(new String[]{a[1]}); ss.setEnabledCipherSuites(new String[]{a[2]});
  System.out.println("legacy server up "+a[1]+" "+a[2]); System.out.flush();
  while(true){ final SSLSocket s=(SSLSocket)ss.accept(); new Thread(()->serve(s)).start(); } }
  static void serve(SSLSocket s){ try{
    InputStream in=s.getInputStream(); BufferedReader r=new BufferedReader(new InputStreamReader(in,StandardCharsets.ISO_8859_1)); String l=r.readLine(); String h; String cookie="-"; int len=0; String ae="-"; String inm=null;
    HEADERS.clear(); HEADERS.add(l);
    while((h=r.readLine())!=null&&!h.isEmpty()){ HEADERS.add(h); String lc=h.toLowerCase(); if(lc.startsWith("cookie:")) cookie=h.substring(7).trim(); if(lc.startsWith("content-length:")) len=Integer.parseInt(h.substring(15).trim()); if(lc.startsWith("accept-encoding:")) ae=h.substring(16).trim(); }
    char[] bb=new char[len]; int off=0; while(off<len){int k=r.read(bb,off,len-off); if(k<0)break; off+=k;} String reqBody=new String(bb,0,off);
    String path=l.split(" ")[1]; String me="https://127.0.0.1:"+PORT;
    // The real modem closes the connection, with no response at all, for a request it refuses.
    // A stale session cookie is one thing it refuses; the app has to recover from that.
    if(cookie.indexOf("stale=1")>=0){ System.out.println("server closed on stale cookie: "+path); s.close(); return; }
    // This firmware refuses a login that arrives as a GET with the credentials in the query: it
    // closes the connection with no response at all. Same shape as the user's phone.
    if(path.indexOf("?")>=0 && path.toLowerCase().indexOf("frm_username=")>=0){
      System.out.println("server closed on a GET login (no token, credentials in the query)"); s.close(); return; }
    System.out.println("server saw ["+s.getSession().getProtocol()+" "+s.getSession().getCipherSuite()+"] "+l+" cookie="+cookie+" ae="+ae);
    if(DUMP) { System.out.println("--- request headers as the modem sees them ---");
      for(String x : HEADERS) System.out.println("   "+x);
      System.out.println("--- end ---"); }
    OutputStream o=s.getOutputStream(); String hd; byte[] body=new byte[0];
    String etagOf = PACKSRV ? (SHARED ? "\"shared\"" : "\"" + Integer.toHexString((path + (V2 ? ":v2" : ":v1")).hashCode()) + "\"") : null;
    if(PACKSRV && path.equals("/switch-shared")){ SHARED=true; System.out.println("server: one ETag for every file now");
      o.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 6\r\n\r\nSHARE\n".getBytes()); o.flush(); s.close(); return; }
    if(path.equals("/switch-logout")){ LOGGED=false; System.out.println("server: the session ended");
      o.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 4\r\n\r\nOUT\n".getBytes()); o.flush(); s.close(); return; }
    if(PACKSRV && path.equals("/switch-v2")){ V2=true; System.out.println("server: every asset changed to v2");
      o.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 3\r\n\r\nv2\n".getBytes()); o.flush(); s.close(); return; }
    if(PACKSRV && path.equals("/switch-gone")){ GONE=true; System.out.println("server: /js/a3.js is gone now");
      o.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 5\r\n\r\nGONE\n".getBytes()); o.flush(); s.close(); return; }
    if(PACKSRV && GONE && path.equals("/js/a3.js")){ System.out.println("server answered 404 for "+path);
      o.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes()); o.flush(); s.close(); return; }
    if(inm!=null && (PACKSRV && SHARED || !PACKSRV || inm.equals(etagOf))){ System.out.println("server answered 304 for "+path+" (it saw if-none-match"+(PACKSRV?" matching":"")+")"); o.write("HTTP/1.1 304 Not Modified\r\nContent-Length: 0\r\n\r\n".getBytes()); o.flush(); s.close(); return; }
    if(l.startsWith("POST ")&&path.equals("/")){
        // What this firmware demands of a login, and why it refuses: the same rules his page implies.
        String u=field(reqBody,"Frm_Username"), p=field(reqBody,"Frm_Password");
        String t=field(reqBody,"Frm_Logintoken"), decoy=field(reqBody,"FakePasPassword");
        boolean ses=hasSession(cookie);
        if(Boolean.getBoolean("refuse.first.post") && !FIRST_REFUSED){ FIRST_REFUSED=true; t=null;
          System.out.println("server refusing the first POST on purpose"); }
        String why=null;
        if(u==null||u.length()==0) why="no user name";
        else if(p==null||p.length()==0) why="no password";
        else if(decoy!=null&&decoy.length()>0) why="decoy password filled";
        else if(TOKSESSION && lastTokenSessionless) why="token read with no session";
        else if(t==null||!t.equals(TOKEN)) why="no token";
        else if(!ses) why="no session cookie";
        if(why==null){ body=((SESS||HOSTILE) ? dashboardPage() : "<html><body>WELCOME DASHBOARD</body></html>").getBytes();
          if(SESS) LOGGED=true;
          hd="HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: "+body.length+"\r\n"
             +"Set-Cookie: SESSION=on; Path=/\r\n"+"\r\n";
          System.out.println("server accepted POST / login: userlen="+u.length()+" passlen="+p.length()+" tokenlen="+t.length()+" cookie=true"); }
        else { body=loginPage().getBytes();
          // A refusal is where his modem hands the session out: the next token read carries it, which
          // is exactly the sequence the 3.7 log shows.
          hd="HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "+body.length+"\r\n"
             +(TOKSESSION?"Set-Cookie: SESSID=s"+(++sessCounter)+"; Path=/\r\n":"")+"\r\n";
          System.out.println("server refused POST / login: reason="+why+" userlen="+(u==null?0:u.length())
              +" passlen="+(p==null?0:p.length())+" decoylen="+(decoy==null?0:decoy.length())
              +" token="+(t!=null)+" cookie="+ses+" (answered the login page)"); } }
    else if(path.indexOf("logintoken_lua.lua")>=0) { long dl=Long.getLong("token.delay.ms",0L);
        if(dl>0){ try{ Thread.sleep(dl); }catch(Exception ig){} System.out.println("server delayed the token by "+dl+" ms"); }
        boolean ses = hasSession(cookie);
        if(TOKSESSION){
          lastTokenSessionless = !ses;
          if(ses){ body=("<ajax_response_xml_root>"+TOKEN+"</ajax_response_xml_root>").getBytes();
            hd="HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nSet-Cookie: TOKSESS=tk1; Path=/\r\nContent-Length: "+body.length+"\r\n\r\n"; }
          else { body="<ajax_response_xml_root>00000000</ajax_response_xml_root>".getBytes();
            hd="HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n"
              +(SESSONLYPOST?"":"Set-Cookie: SESSID=s"+(++sessCounter)+"; Path=/\r\n")
              +"Content-Length: "+body.length+"\r\n\r\n"; }
          System.out.println("server token: session="+ses+" sessionless="+lastTokenSessionless); }
        else { body=("<ajax_response_xml_root>"+TOKEN+"</ajax_response_xml_root>").getBytes();
          hd="HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nSet-Cookie: TOKSESS=tk1; Path=/\r\nContent-Length: "+body.length+"\r\n\r\n"; } }
    else if(path.equals("/r1")) hd="HTTP/1.1 302 Found\r\nLocation: r2\r\nSet-Cookie: A=1; Path=/; Secure\r\nContent-Length: 0\r\n\r\n";
    else if(path.equals("/r2")) hd="HTTP/1.1 301 Moved\r\nLocation: "+me+"/final\r\nSet-Cookie: B=2; Path=/; Domain=127.0.0.1\r\nContent-Length: 0\r\n\r\n";
    else if(path.equals("/httpredir")) hd="HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:"+PORT+"/final\r\nContent-Length: 0\r\n\r\n";
    else if(path.equals("/loop1")) hd="HTTP/1.1 302 Found\r\nLocation: /loop2\r\nContent-Length: 0\r\n\r\n";
    else if(path.equals("/loop2")) hd="HTTP/1.1 302 Found\r\nLocation: "+me+"/loop1\r\nContent-Length: 0\r\n\r\n";
    else if(path.equals("/offsite")) hd="HTTP/1.1 302 Found\r\nLocation: https://example.com/\r\nContent-Length: 0\r\n\r\n";
    else if(path.equals("/post")) { body=("posted:"+reqBody+" cookie="+cookie).getBytes(); hd="HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: "+body.length+"\r\n\r\n"; }
    else if(path.equals("/307")) hd="HTTP/1.1 307 Temporary Redirect\r\nLocation: /post\r\nContent-Length: 0\r\n\r\n";
    else if(path.equals("/abs")) { body=("<html><a href=\""+me+"/x\">x</a> <img src=\"http://127.0.0.1:"+PORT+"/y.png\"><script>var u='https://127.0.0.1/z';</script></html>").getBytes(); hd="HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "+body.length+"\r\n\r\n"; }
    else if(path.equals("/app.js")) { body=("var base=\""+me+"\";").getBytes(); hd="HTTP/1.1 200 OK\r\nContent-Type: application/x-javascript\r\nContent-Length: "+body.length+"\r\n\r\n"; }
    else if(path.equals("/chunkgz")) { ByteArrayOutputStream bo=new ByteArrayOutputStream(); GZIPOutputStream gz=new GZIPOutputStream(bo); gz.write(("<html>"+me+"/chunk-gz</html>").getBytes()); gz.close(); byte[] z=bo.toByteArray();
        o.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Encoding: gzip\r\nTransfer-Encoding: chunked\r\n\r\n").getBytes());
        int half=z.length/2; o.write((Integer.toHexString(half)+"\r\n").getBytes()); o.write(z,0,half); o.write("\r\n".getBytes());
        o.write((Integer.toHexString(z.length-half)+"\r\n").getBytes()); o.write(z,half,z.length-half); o.write("\r\n0\r\n\r\n".getBytes()); o.flush(); s.close(); return; }
    else if(path.equals("/")) { lastRootCookie=cookie; rootCount++;
        boolean live = HOSTILE ? cookie.indexOf("SESSION=on")>=0 : (SESS ? LOGGED : cookie.indexOf("SESSION=on")>=0);
        body=(live ? dashboardPage() : loginPage()).getBytes();
        // His firmware's login page is what hands the session out: "modem set _TESTCOOKIESUPPORT,SID
        // on GET /" in his 3.8 log, before any POST. Under -Dtoken.session the mock does the same.
        String setc = (!live && TOKSESSION && !SESSONLYPOST)
            ? "Set-Cookie: _TESTCOOKIESUPPORT=1; Path=/\r\nSet-Cookie: SID=s"+(++sessCounter)+"; Path=/\r\n" : "";
        hd="HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "+body.length+"\r\n"
           +setc+"\r\n"; }
    // The modem's own log download: the bytes as an attachment, which a WebView drops silently.
    else if(path.equals("/log_download.lua")) { body=("LOG LINE 1 Informational\nLOG LINE 2 Informational\n").getBytes();
        hd="HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Disposition: attachment; filename=\"system_log.txt\"\r\nContent-Length: "+body.length+"\r\n\r\n"; }
    // The same thing with no disposition, only an opaque type.
    else if(path.equals("/backup.bin")) { body=new byte[]{1,2,3,4,5}; hd="HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: "+body.length+"\r\n\r\n"; }
    else if(path.equals("/last-cookie")) { body=(rootCount+" "+(lastRootCookie.isEmpty()?"-":lastRootCookie)).getBytes();
        hd="HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: "+body.length+"\r\n\r\n"; }
    else if(path.endsWith(".css")) { body=("body{color:#111;font:12px sans-serif}"+(V2?"/*v2*/":"")).getBytes(); hd="HTTP/1.1 200 OK\r\nContent-Type: text/css\r\nContent-Length: "+body.length+"\r\n\r\n"; }
    else if(path.endsWith(".js")) { body=("var modem=1;function f(){return \""+path+"\";}"+(V2?"/*v2*/":"")).getBytes(); hd="HTTP/1.1 200 OK\r\nContent-Type: application/x-javascript\r\nContent-Length: "+body.length+"\r\n\r\n"; }
    else if(path.endsWith(".gif")) { body=new byte[]{71,73,70,56,57,97,1,0,1,0}; hd="HTTP/1.1 200 OK\r\nContent-Type: image/gif\r\nContent-Length: "+body.length+"\r\n\r\n"; }
    else { body=("<html><body>MODEM LOGIN PAGE OK "+path+" cookie="+cookie+"</body></html>").getBytes(); hd="HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: "+body.length+"\r\n\r\n"; }
    if(PACKSRV && etagOf!=null && hd!=null && hd.startsWith("HTTP/1.1 200")){ int cut=hd.lastIndexOf("\r\n\r\n");
      hd=hd.substring(0,cut)+"\r\nETag: "+etagOf+"\r\nLast-Modified: Mon, 07 Dec 2026 10:00:00 GMT"+hd.substring(cut); }
    o.write(hd.getBytes(StandardCharsets.ISO_8859_1)); o.write(body); o.flush(); s.close(); }catch(Exception e){System.out.println("server err "+e.getMessage());} } }
