package cloud.aether.controller.api;

import cloud.aether.api.model.Login;
import cloud.aether.controller.security.AccountService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {
    private final AccountService accounts;
    private final ControllerConfig config;

    AuthController(AccountService accounts, ControllerConfig config) {
        this.accounts = accounts;
        this.config = config;
    }

    /** Starts a session. Browsers (requests with the header {@code X-Aether-Client: dashboard}) get a cookie that scripts cannot read. */
    @PostMapping("/login")
    @Access(Access.Level.ANYONE)
    Login.Response login(@RequestBody Login.Request credentials, HttpServletRequest request, HttpServletResponse response) {
        Web.audit(request, "username", String.valueOf(credentials.username()));
        var session = accounts.login(credentials, Web.ip(request), request.getHeader("User-Agent"));
        if (!"dashboard".equals(request.getHeader(Web.CLIENT_HEADER))) {
            return session;
        }
        setCookie(response, session.token(), Duration.ofDays(config.security().sessionMaxDays()));
        return new Login.Response(null, session.expiresAt(), session.identity());
    }

    private void setCookie(HttpServletResponse response, String value, Duration age) {
        response.addHeader("Set-Cookie", ResponseCookie.from(Web.COOKIE, value).httpOnly(true).secure(config.security().secureCookies()).sameSite("Strict").path("/")
            .maxAge(age).build().toString());
    }

    @PostMapping("/logout")
    @Access(Access.Level.SIGNED_IN)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest request, HttpServletResponse response) {
        accounts.logout(Web.require(request));
        setCookie(response, "", Duration.ZERO);
    }

    @GetMapping("/me")
    @Access(value = Access.Level.SIGNED_IN, standby = true)
    Login.Identity me(HttpServletRequest request) {
        return accounts.identity(Web.require(request));
    }

    @PostMapping("/password")
    @Access(Access.Level.SIGNED_IN)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changePassword(@RequestBody Login.ChangePassword change, HttpServletRequest request) {
        accounts.changePassword(Web.require(request), change);
    }

    @GetMapping("/sessions")
    @Access(Access.Level.SIGNED_IN)
    List<Login.Session> sessions(HttpServletRequest request) {
        return accounts.sessions(Web.require(request));
    }

    @DeleteMapping("/sessions/{id}")
    @Access(Access.Level.SIGNED_IN)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void endSession(@PathVariable String id, HttpServletRequest request) {
        accounts.endSession(Web.require(request), id);
    }
}
