package com.tasktohuman;

import static com.tasktohuman.FakeTransport.problem;
import static com.tasktohuman.Fixtures.api;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tasktohuman.FakeTransport.Reply;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Access tokens on the main client. */
class AccessTokenTest {
    private static final Reply REFUSED =
            problem(401, "unauthorized", "www-authenticate", "Bearer error=\"invalid_token\"");

    private final FakeTime time = new FakeTime();

    private static List<String> tokens(FakeTransport transport) {
        return transport.sent.stream().map(s -> s.headers().get("Authorization").substring(7)).toList();
    }

    private TaskToHuman client(FakeTransport transport, AccessTokenSource source) {
        return TaskToHuman.builder().accessTokenSource(source).http(time.options(transport).maxRetries(0).build()).build();
    }

    @Test
    void aSourceIsAskedBeforeEveryRequest() {
        FakeTransport transport = new FakeTransport(problem(503, "x"), api("me").reply());
        AtomicInteger count = new AtomicInteger();
        TaskToHuman client = TaskToHuman.builder()
                .accessTokenSource(() -> "token-" + count.incrementAndGet())
                .http(time.options(transport).build()).build();
        client.getMe();
        client.getMe();
        assertEquals(List.of("token-1", "token-2", "token-3"), tokens(transport));
    }

    @Test
    void aRefusedTokenIsRenewedOnceAlsoWithRetriesOff() {
        List<String> refused = new ArrayList<>();
        AccessTokenSource source = new AccessTokenSource() {
            @Override
            public String accessToken() {
                return "old";
            }

            @Override
            public String refreshAccessToken(String refusedToken) {
                refused.add(refusedToken);
                return "new";
            }
        };
        FakeTransport transport = new FakeTransport(REFUSED, api("me").reply());
        client(transport, source).getMe();
        assertEquals(List.of("old", "new"), tokens(transport));
        assertEquals(List.of("old"), refused);

        FakeTransport always = new FakeTransport(REFUSED);
        assertThrows(AuthenticationException.class, () -> client(always, source).getMe());
        assertEquals(2, always.sent.size());
    }

    @Test
    void another401OrAFixedTokenIsNotRenewed() {
        FakeTransport other = new FakeTransport(problem(401, "unauthorized", "WWW-Authenticate", "Bearer"));
        assertThrows(AuthenticationException.class, () -> client(other, () -> "t").getMe());
        assertEquals(1, other.sent.size());

        FakeTransport fixed = new FakeTransport(REFUSED);
        TaskToHuman client = TaskToHuman.builder().accessToken("fixed").http(time.options(fixed).build()).build();
        assertThrows(AuthenticationException.class, client::getMe);
        assertEquals(List.of("fixed"), tokens(fixed));
    }

    @Test
    void aTokenThatCannotBeAHeaderIsRefusedWithoutQuotingIt() {
        FakeTransport transport = new FakeTransport(api("me").reply());
        for (String bad : new String[] {null, "", "secret\ntoken"}) {
            TaskToHumanException error = assertThrows(TaskToHumanException.class, () -> client(transport, () -> bad).getMe());
            assertFalse(error.getMessage().contains("secret"));
        }
        assertEquals(0, transport.sent.size());
    }
}
