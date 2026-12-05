package net.coolhome.companion;

import java.util.*;

/** Request shapes for the account lifecycle (official V1.2.5 IUserServiceImpl/HttpUrl). */
public final class AccountOfflineTest {
  static int checks;

  static void check(boolean ok, String m) {
    checks++;
    if (!ok) throw new AssertionError(m);
  }

  static final class Rec implements QuecAccountClient.Transport {
    final List<String[]> calls = new ArrayList<>();
    String reply = "{\"code\":200,\"data\":true}";

    public String exchange(String method, String url, String auth, String type, String body) {
      calls.add(new String[] {method, url, auth, type, body});
      return reply;
    }
  }

  public static void main(String[] a) throws Exception {
    Properties p = new Properties();
    p.setProperty("baseUrl", "https://iot-api.elboni.net");
    p.setProperty("userDomain", "D");
    Rec r = new Rec();
    QuecAccountClient c = new QuecAccountClient(p, r);

    check(c.isRegistered(" a@b.co "), "registered flag");
    String[] x = r.calls.get(0);
    check(x[0].equals("GET") && x[1].equals("https://iot-api.elboni.net/v2/enduser/enduserapi/checkEmailRegister?email=a%40b.co&userDomain=D") && x[4] == null, "check URL " + x[1]);

    c.sendCode("a@b.co", QuecAccountClient.CODE_REGISTER, null);
    x = r.calls.get(1);
    check(x[0].equals("POST") && x[1].equals("https://iot-api.elboni.net/v2/mail/enduserapi/v2/sendEmail"), "send URL");
    check(x[3].startsWith("application/x-www-form-urlencoded") && x[4].equals("email=a%40b.co&emailType=1&userDomain=D"), "send form " + x[4]);
    check(x[2] == null, "no auth for sign-up code");

    c.checkCode("a@b.co", "123456", true, null);
    x = r.calls.get(2);
    check(x[0].equals("GET") && x[1].endsWith("/v2/enduser/enduserapi/validateEmailCodeByUser?email=a%40b.co&code=123456&isDisabled=2"), "validate keep " + x[1]);
    check(!x[1].contains("userDomain"), "no userDomain on validate");
    c.checkCode("a@b.co", "123456", false, "tok");
    check(r.calls.get(3)[1].endsWith("isDisabled=1") && "tok".equals(r.calls.get(3)[2]), "delete validate consumes, authed");

    c.setNickname("tok", " Adam1 ");
    x = r.calls.get(4);
    check(x[0].equals("PUT") && x[1].endsWith("/v2/enduser/enduserapi/setUserInfo") && x[4].equals("nikeName=Adam1"), "nickname " + x[4]);
    c.setTemperatureUnit("tok", QuecAccountClient.UNIT_F);
    check(r.calls.get(5)[4].equals("temperatureUnits=2"), "unit");

    c.logout("tok");
    x = r.calls.get(6);
    check(x[0].equals("DELETE") && x[1].endsWith("/v2/enduser/enduserapi/userLogout") && x[4] == null, "logout");
    c.deleteAccount("tok", QuecAccountClient.DELETE_IN_7_DAYS);
    check(r.calls.get(7)[0].equals("DELETE") && r.calls.get(7)[1].endsWith("/userDelete?type=2"), "delete 7 days");

    int before = r.calls.size();
    for (Runnable bad :
        new Runnable[] {
          () -> run(() -> c.checkCode("a@b.co", "12345", true, null)),
          () -> run(() -> c.sendCode("not-an-email", 1, null)),
          () -> run(() -> c.setNickname("tok", "A")),
          () -> run(() -> c.register("a@b.co", "abcdef".toCharArray(), "123456", "V1", "V1")),
          () -> run(() -> c.register("a@b.co", "123456".toCharArray(), "123456", "V1", "V1")),
          () -> run(() -> c.resetPassword("a@b.co", "123456", "ab1".toCharArray())),
        }) {
      try {
        bad.run();
        throw new AssertionError("accepted bad input");
      } catch (IllegalArgumentException e) {
        check(true, "rejected");
      }
    }
    check(r.calls.size() == before, "nothing sent for invalid input");
    check(QuecAccountClient.PASSWORD.matcher("abc123").matches() && !QuecAccountClient.PASSWORD.matcher("!!!!!!").matches(), "password rule");

    r.reply = "{\"code\":5027,\"msg\":\"x\"}";
    try {
      c.sendCode("a@b.co", 1, null);
      throw new AssertionError("expected refusal");
    } catch (QuecAccountClient.AccountException e) {
      check(e.code == 5027 && e.getMessage().contains("already has an account"), "friendly error");
    }
    r.reply = "{\"code\":5032}";
    try {
      c.logout("tok");
      throw new AssertionError("expected session");
    } catch (TokenSource.SessionExpiredException e) {
      check(true, "session code");
    }
    System.out.println("AccountOfflineTest passed " + checks + " checks");
  }

  interface Io {
    void go() throws Exception;
  }

  static void run(Io io) {
    try {
      io.go();
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }
}
