package com.projectplanner.chat;

import com.projectplanner.auth.JwtKeys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChatAddressesTest {

    private static final String TOKEN = "abcdefghijklmnopqrstuvwx";
    private static final String SLACK_PATH = "/services/T0TEST/B0TEST/" + TOKEN;
    private static final String DISCORD_PATH = "/api/webhooks/123456789012345678/" + TOKEN + "_-" + TOKEN;

    private static ChatAddresses addresses(String hosts) {
        return new ChatAddresses(Optional.ofNullable(hosts), new JwtKeys("a-secret-of-at-least-thirty-two-bytes"));
    }

    private final ChatAddresses addresses = addresses("chat.example.com, team.example.org:8443");

    @Test
    void takesTheAddressesTheChatsHandOut() {
        assertThat(addresses.check(ChatKind.SLACK, "https://hooks.slack.com" + SLACK_PATH))
                .contains(URI.create("https://hooks.slack.com" + SLACK_PATH));
        assertThat(addresses.check(ChatKind.SLACK, "https://HOOKS.Slack.com" + SLACK_PATH))
                .contains(URI.create("https://hooks.slack.com" + SLACK_PATH));
        for (String host : new String[] {"discord.com", "discordapp.com", "ptb.discord.com", "canary.discord.com"}) {
            assertThat(addresses.check(ChatKind.DISCORD, "https://" + host + DISCORD_PATH)).as(host).isPresent();
        }
        assertThat(addresses.check(ChatKind.DISCORD, "https://discord.com/api/v10/webhooks/123/" + TOKEN)).isPresent();
        assertThat(addresses.check(ChatKind.MATTERMOST, "https://chat.example.com/hooks/" + TOKEN)).isPresent();
        assertThat(addresses.check(ChatKind.MATTERMOST, "https://team.example.org:8443/mattermost/hooks/" + TOKEN)).isPresent();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://hooks.slack.com",
            "ftp://hooks.slack.com",
            "//hooks.slack.com",
            "https://hooks.slack.com.evil.test",
            "https://evil-hooks.slack.com",
            "https://xhooks.slack.com",
            "https://slack.com",
            "https://hooks.slack.com:443",
            "https://hooks.slack.com:8080",
            "https://hooks.slack.com.",
            "https://user@hooks.slack.com",
            "https://user:pass@hooks.slack.com",
            "https://hooks.slack.com@evil.test",
            "https://hooks.slack.com:x@evil.test",
            "https://evil.test#@hooks.slack.com",
            "https://evil.test?@hooks.slack.com",
            "https://evil.test\\@hooks.slack.com",
            "https://evil.test/hooks.slack.com",
            "https://hooks.slack.com%2eevil.test",
            "https://hooks\u3002slack\u3002com",
            "https://127.0.0.1",
            "https://[::1]",
            "https://localhost",
            "https://chat.example.com",
            " https://hooks.slack.com",
    })
    void refusesEveryOtherHostWithTheRightPath(String origin) {
        assertThat(addresses.check(ChatKind.SLACK, origin + SLACK_PATH)).isEmpty();
        assertThat(addresses.check(ChatKind.DISCORD, origin + DISCORD_PATH)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "/", "/services", "/services/T0/B0/short", "/services/T0TEST/B0TEST/../abcdefghijklmnopqrstuvwx",
            "/services/T0TEST/B0TEST/abcdefghijklmnopqrstuvwx?x=1", "/services/T0TEST/B0TEST/abcdefghijklmnopqrstuvwx#x",
            "/services/T0TEST/B0TEST/abcdefghijklmnopqrstuvwx\n", "/services/T0TEST/B0TEST/abcdefghijkl%6dnopqrstuvwx",
            "/services//T0TEST/B0TEST/abcdefghijklmnopqrstuvwx", "/workflows/T0TEST/B0TEST/abcdefghijklmnopqrstuvwx",
            "/services/T0TEST/B0TEST/abcdefghijklmnopqrstuvwx/more", "\r\nHost: evil.test\r\n/services/T0TEST/B0TEST/abcdefghijklmnopqrstuvwx",
    })
    void refusesEveryOtherPathOnTheRightHost(String path) {
        assertThat(addresses.check(ChatKind.SLACK, "https://hooks.slack.com" + path)).isEmpty();
    }

    @Test
    void aKindOnlyTakesItsOwnAddresses() {
        assertThat(addresses.check(ChatKind.DISCORD, "https://hooks.slack.com" + SLACK_PATH)).isEmpty();
        assertThat(addresses.check(ChatKind.SLACK, "https://discord.com" + DISCORD_PATH)).isEmpty();
        assertThat(addresses.check(ChatKind.MATTERMOST, "https://hooks.slack.com/hooks/" + TOKEN)).isEmpty();
        assertThat(addresses.check(ChatKind.DISCORD, "https://discord.com" + DISCORD_PATH + "/slack")).isEmpty();
    }

    @Test
    void mattermostIsHeldToTheHostsAndPortsTheServerNames() {
        for (String host : new String[] {"chat.example.com:8443", "chat.example.com:443", "team.example.org", "team.example.org:8444",
                "chat.example.com.evil.test", "x.chat.example.com", "example.com", "127.0.0.1"}) {
            assertThat(addresses.check(ChatKind.MATTERMOST, "https://" + host + "/hooks/" + TOKEN)).as(host).isEmpty();
        }
        assertThat(addresses.check(ChatKind.MATTERMOST, "http://chat.example.com/hooks/" + TOKEN)).isEmpty();
        assertThat(addresses.check(ChatKind.MATTERMOST, "https://chat.example.com/api/v4/users/" + TOKEN)).isEmpty();
    }

    @Test
    void mattermostIsOnlyOfferedWhenAHostIsNamed() {
        assertThat(addresses.offered()).containsExactly(ChatKind.SLACK, ChatKind.MATTERMOST, ChatKind.DISCORD);
        for (String none : new String[] {null, "", " , "}) {
            assertThat(addresses(none).offered()).containsExactly(ChatKind.SLACK, ChatKind.DISCORD);
            assertThat(addresses(none).check(ChatKind.MATTERMOST, "https://chat.example.com/hooks/" + TOKEN)).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://chat.example.com", "*.example.com", "chat.example.com/hooks", "chat..example.com", "chat.example.com:99999",
            "user@chat.example.com", "chat_example", "chat.example.com:"})
    void aListOfHostsThatIsNotOneStopsTheServer(String hosts) {
        assertThatThrownBy(() -> addresses(hosts)).isInstanceOf(IllegalStateException.class).hasMessageContaining("CHAT_WEBHOOK_HOSTS");
    }

    @Test
    void theStoredAddressIsSealed() {
        URI address = URI.create("https://hooks.slack.com" + SLACK_PATH);
        assertThat(addresses.seal(address)).doesNotContain("slack").doesNotContain(TOKEN);
        assertThat(addresses.open(addresses.seal(address))).isEqualTo(address.toString());
    }
}
