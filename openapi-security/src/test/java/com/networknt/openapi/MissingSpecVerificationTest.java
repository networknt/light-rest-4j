package com.networknt.openapi;

import com.networknt.client.oauth.TokenInfo;
import com.networknt.config.Config;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.monad.Result;
import com.networknt.monad.Success;
import com.networknt.security.JwtVerifier;
import com.networknt.security.SecurityConfig;
import com.networknt.security.SwtVerifier;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import io.undertow.util.Methods;
import org.jose4j.jwt.JwtClaims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.util.SetSystemProperty;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SetSystemProperty(key = "light_4j_config_password", value = "light")
class MissingSpecVerificationTest {
    private Map<String, Object> original;
    private SecurityConfig jwtConfig;
    private SecurityConfig swtConfig;
    private JwtVerifier jwtVerifier;
    private SwtVerifier swtVerifier;

    @BeforeEach
    void enableScopeChecks() {
        jwtConfig = JwtVerifyHandler.config;
        swtConfig = SwtVerifyHandler.config;
        jwtVerifier = JwtVerifyHandler.jwtVerifier;
        swtVerifier = SwtVerifyHandler.swtVerifier;
        original = Config.getInstance().getJsonMapConfig(SecurityConfig.CONFIG_NAME);
        var settings = new HashMap<>(original);
        settings.put("enableVerifyScope", true);
        settings.put("skipVerifyScopeWithoutSpec", true);
        settings.put("passThroughClaims", Map.of("sub", "X-Subject"));
        Config.getInstance().putInConfigCache(SecurityConfig.CONFIG_NAME, settings);
    }

    @AfterEach
    void restoreSecurity() {
        Config.getInstance().putInConfigCache(SecurityConfig.CONFIG_NAME, original);
        SecurityConfig.load();
        JwtVerifyHandler.config = jwtConfig;
        SwtVerifyHandler.config = swtConfig;
        JwtVerifyHandler.jwtVerifier = jwtVerifier;
        SwtVerifyHandler.swtVerifier = swtVerifier;
    }

    @Test
    void jwtForwardsOnceAfterApplyingClaims() throws Exception {
        var handler = new JwtVerifyHandler();
        JwtVerifyHandler.jwtVerifier = new JwtVerifier(SecurityConfig.load()) {
            @Override
            public JwtClaims verifyJwt(String token, boolean ignoreExpiry, boolean isToken, String prefix,
                                       String path, List<String> services) {
                var claims = new JwtClaims();
                claims.setSubject("verified");
                return claims;
            }
        };
        assertSingleVerifiedCall(handler);
    }

    @Test
    void swtForwardsOnceAfterApplyingClaims() throws Exception {
        var handler = new SwtVerifyHandler();
        SwtVerifyHandler.swtVerifier = new SwtVerifier(SecurityConfig.load()) {
            @Override
            public Result<TokenInfo> verifySwt(String token, String path, List<String> services,
                                               String clientId, String secret) {
                var info = new TokenInfo();
                info.setSub("verified");
                return Success.of(info);
            }
        };
        assertSingleVerifiedCall(handler);
    }

    private static void assertSingleVerifiedCall(MiddlewareHandler handler) throws Exception {
        var exchange = new HttpServerExchange(null);
        exchange.setRequestMethod(Methods.GET).setRequestPath("/no-spec").setRequestURI("/no-spec");
        exchange.putAttachment(OpenApiHandler.ROUTING, new OpenApiRouting(null, null));
        exchange.getRequestHeaders().put(Headers.AUTHORIZATION, "Bearer test-credential");
        var observed = new ArrayList<String>();
        handler.setNext(request -> observed.add(request.getRequestHeaders().getFirst("X-Subject")));
        handler.handleRequest(exchange);
        assertEquals(List.of("verified"), observed);
    }

    @Test
    void skipRequiresWholeSegments() {
        var jwt = new JwtVerifyHandler();
        var simple = new SimpleJwtVerifyHandler();
        for (String path : List.of("/oauth2", "/oauth2/token", "/oauth2-admin", "/oauth2@other")) {
            var exchange = new HttpServerExchange(null).setRequestPath(path);
            boolean skip = path.equals("/oauth2") || path.equals("/oauth2/token");
            assertEquals(skip, jwt.isSkipAuth(exchange), path);
            assertEquals(skip, simple.isSkipAuth(exchange), path);
        }
    }
}
