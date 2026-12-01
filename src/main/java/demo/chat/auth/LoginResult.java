package demo.chat.auth;

public final class LoginResult {
    public final String token;
    public final Principal principal;

    public LoginResult(String token, Principal principal) {
        this.token = token;
        this.principal = principal;
    }
}
