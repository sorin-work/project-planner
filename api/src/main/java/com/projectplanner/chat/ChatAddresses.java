package com.projectplanner.chat;

import com.projectplanner.auth.JwtKeys;
import com.projectplanner.common.SecretBox;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which addresses the server posts to. A manager types the address and the server calls it,
 * so this is what keeps it from calling anything else, such as a service that only the
 * server can reach. Slack and Discord are held to their own hosts. Mattermost runs anywhere:
 * whoever runs this server names its hosts in CHAT_WEBHOOK_HOSTS, and without that the kind
 * is not offered.
 *
 * <p>An address has to match one pattern as a whole, and the one that is called is put
 * together from the parts that matched. There is no user name, no query and no escaping in
 * it, so there is nothing two readers of an address could understand differently.
 */
@Startup
@ApplicationScoped
public class ChatAddresses {

    private static final String LABEL = "[a-z0-9](?:[a-z0-9-]*[a-z0-9])?";
    private static final Pattern HOST = Pattern.compile(LABEL + "(?:\\." + LABEL + ")*(?::([0-9]{1,5}))?");
    private static final Pattern ADDRESS = Pattern.compile("https://([A-Za-z0-9.-]+(?::[0-9]{1,5})?)(/[A-Za-z0-9/_-]+)");

    private static final Set<String> SLACK_HOSTS = Set.of("hooks.slack.com");
    /** The app of the test versions copies addresses on their hosts, and old webhooks have the old domain. */
    private static final Set<String> DISCORD_HOSTS = Set.of("discord.com", "ptb.discord.com", "canary.discord.com", "discordapp.com");

    private static final Pattern SLACK_PATH = Pattern.compile("/services/[A-Za-z0-9]+/[A-Za-z0-9]+/[A-Za-z0-9]{16,}");
    private static final Pattern DISCORD_PATH = Pattern.compile("/api/(?:v[0-9]+/)?webhooks/[0-9]+/[A-Za-z0-9_-]{16,}");
    private static final Pattern MATTERMOST_PATH = Pattern.compile("(?:/[A-Za-z0-9_-]+)*/hooks/[A-Za-z0-9]{16,}");

    private final Set<String> mattermostHosts;
    private final SecretBox box;

    public ChatAddresses(@ConfigProperty(name = "planner.chat.webhook-hosts") Optional<String> hosts, JwtKeys keys) {
        this.mattermostHosts = hosts(hosts.orElse(""));
        this.box = new SecretBox(keys.key().getEncoded(), "chat webhook addresses v1");
    }

    static Set<String> hosts(String configured) {
        Set<String> hosts = new TreeSet<>();
        for (String entry : configured.split("[,\\s]+")) {
            if (entry.isEmpty()) {
                continue;
            }
            String host = entry.toLowerCase(Locale.ROOT);
            Matcher parts = HOST.matcher(host);
            if (!parts.matches() || (parts.group(1) != null && Integer.parseInt(parts.group(1)) > 65535)) {
                throw new IllegalStateException("CHAT_WEBHOOK_HOSTS is a list of host names such as chat.example.com or "
                        + "chat.example.com:8443, without https:// and without wildcards");
            }
            hosts.add(host);
        }
        return hosts;
    }

    /** The kinds of chat this server can post to. */
    public List<ChatKind> offered() {
        return Arrays.stream(ChatKind.values()).filter(this::offers).toList();
    }

    public boolean offers(ChatKind kind) {
        return kind != ChatKind.MATTERMOST || !mattermostHosts.isEmpty();
    }

    /** The address to call, when it is one of this kind of chat on a host the server may call. */
    public Optional<URI> check(ChatKind kind, String address) {
        Matcher parts = ADDRESS.matcher(address);
        if (!parts.matches()) {
            return Optional.empty();
        }
        String host = parts.group(1).toLowerCase(Locale.ROOT);
        String path = parts.group(2);
        boolean allowed = switch (kind) {
            case SLACK -> SLACK_HOSTS.contains(host) && SLACK_PATH.matcher(path).matches();
            case DISCORD -> DISCORD_HOSTS.contains(host) && DISCORD_PATH.matcher(path).matches();
            case MATTERMOST -> mattermostHosts.contains(host) && MATTERMOST_PATH.matcher(path).matches();
        };
        return allowed ? Optional.of(URI.create("https://" + host + path)) : Optional.empty();
    }

    /** For the database. */
    public String seal(URI address) {
        return box.seal(address.toString());
    }

    /** @throws IllegalArgumentException when JWT_SECRET is another one than when the address was saved */
    public String open(String sealed) {
        return box.open(sealed);
    }
}
