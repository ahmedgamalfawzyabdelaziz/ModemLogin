package com.ahmed.modemlogin;

/** Feeds a ZTE-shaped settings page to the parser and rules, with no network. */
public class AuditTest {
  static int bad;

  static void check(String what, boolean ok, String detail) {
    System.out.println((ok ? "PASS " : "FAIL ") + what + " [" + detail + "]");
    if (!ok) bad++;
  }

  public static void main(String[] a) throws Exception {
    String page = "<html><body><form name='frm'><table>"
      + "<tr><td>SSID</td><td><input type='text' name='SSID' value='WE_5G_Home'></td></tr>"
      + "<tr><td>Hide SSID</td><td><input type='checkbox' name='HideSSID' value='1' checked></td></tr>"
      + "<tr><td>Security Mode</td><td><select name='WlanSecurityMode'>"
      +   "<option value='WEP'>WEP</option><option value='WPA2-PSK' selected>WPA2-PSK</option></select></td></tr>"
      + "<tr><td>WPS</td><td><select name='WPSEnable'><option value='1' selected>Enable</option>"
      +   "<option value='0'>Disable</option></select></td></tr>"
      + "<tr><td>Channel</td><td><select name='WlanChannel'><option value='0'>Auto</option>"
      +   "<option value='6' selected>6</option></select></td></tr>"
      + "<tr><td>Bandwidth</td><td><input type='text' name='WlanBandwidth' value='40'></td></tr>"
      + "<tr><td>DNS Mode</td><td><select name='DnsMode'><option value='0' selected>Auto</option>"
      +   "<option value='1'>Manual</option></select></td></tr>"
      + "</table></form></body></html>";
    SettingsAudit.Result r = SettingsAudit.analyze(page, "admin");
    System.out.println("values read: " + r.values);
    System.out.println("items: " + r.items.size());
    for (SettingsAudit.Item it : r.items) {
      System.out.println(" - " + it.title);
      System.out.println("   why:   " + it.why);
      System.out.println("   where: " + it.where);
    }
    System.out.println("login page detected: " + SettingsAudit.isLoginPage("<form><input name='Frm_Password' type='password'></form>"));
    System.out.println("settings page detected as login: " + SettingsAudit.isLoginPage(page));
    SettingsAudit.Result clean = SettingsAudit.analyze(
      "<td>Security</td><td><select name='WlanSecurityMode'><option value='WPA2-PSK' selected>WPA2-PSK</option></select></td>"
      + "<td>WPS</td><td><input type='checkbox' name='WPSEnable' value='0'></td>", "ahmed");
    System.out.println("clean page items: " + clean.items.size());
    SettingsAudit.Result wep = SettingsAudit.analyze(
      "<td>Security Mode</td><td><select name='WlanSecurityMode'>"
      + "<option value='WEP' selected>WEP</option><option value='WPA2-PSK'>WPA2-PSK</option></select></td>", "admin");
    System.out.println("WEP page items: " + wep.items.size() + " -> " + (wep.items.isEmpty() ? "-" : wep.items.get(0).title));

    check("security mode value is read", "WPA2-PSK".equals(r.values.get("wlansecuritymode")),
        "wlansecuritymode=" + r.values.get("wlansecuritymode"));
    check("WPS value is read", "1".equals(r.values.get("wpsenable")),
        "wpsenable=" + r.values.get("wpsenable"));
    boolean wpsItem = false;
    for (SettingsAudit.Item it : r.items) if (it.title.contains("WPS")) wpsItem = true;
    check("WPS on is reported", wpsItem, "items=" + r.items.size());
    check("the busy page earns several suggestions", r.items.size() >= 5,
        "items=" + r.items.size());
    check("login page is detected",
        SettingsAudit.isLoginPage("<form><input name='Frm_Password' type='password'></form>"), "Frm_Password");
    check("settings page is not a login page", !SettingsAudit.isLoginPage(page), "settings page");
    check("a clean page earns no suggestions", clean.items.isEmpty(),
        "items=" + clean.items.size());
    check("WEP is reported as weak",
        !wep.items.isEmpty() && wep.items.get(0).title.contains("WEP"),
        wep.items.isEmpty() ? "no items" : wep.items.get(0).title);
    System.out.println(bad == 0 ? "ALL AUDIT TESTS PASSED" : bad + " FAILED");
    if (bad != 0) System.exit(1);
  }
}
