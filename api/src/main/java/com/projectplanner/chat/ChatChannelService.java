package com.projectplanner.chat;

import com.projectplanner.activity.ActivityLog;
import com.projectplanner.chat.ChatChannelDtos.ChatChannelResponse;
import com.projectplanner.chat.ChatChannelDtos.CreateChatChannelRequest;
import com.projectplanner.chat.ChatChannelDtos.UpdateChatChannelRequest;
import com.projectplanner.common.ApiException;
import com.projectplanner.org.Membership;
import com.projectplanner.org.Organisation;
import com.projectplanner.project.Project;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.LockModeType;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Adding, changing and removing the channels of an organisation. The callers have checked who asks. */
@ApplicationScoped
public class ChatChannelService {

    /** Every change that is announced reads all of them. */
    static final int MAX_CHANNELS = 20;

    private final ChatAddresses addresses;
    private final ActivityLog activity;
    private final Clock clock;

    public ChatChannelService(ChatAddresses addresses, ActivityLog activity, Clock clock) {
        this.addresses = addresses;
        this.activity = activity;
        this.clock = clock;
    }

    public List<ChatChannelResponse> list(long organisationId) {
        return toResponses(ChatChannel.list("organisationId = ?1 order by lower(name), id", organisationId));
    }

    public ChatChannel create(Membership me, CreateChatChannelRequest request, Project project) {
        // Counted with the organisation's row locked, so that two at the same moment do not both fit.
        Organisation.findById(me.organisationId, LockModeType.PESSIMISTIC_WRITE);
        if (ChatChannel.count("organisationId", me.organisationId) >= MAX_CHANNELS) {
            throw ApiException.conflict("too_many_channels", "An organisation has at most " + MAX_CHANNELS + " chat channels");
        }
        if (!addresses.offers(request.kind())) {
            throw ApiException.badRequest("chat_kind_off", "This server is not set up for " + request.kind().label()
                    + ". Whoever runs it has to name its host in CHAT_WEBHOOK_HOSTS.");
        }
        ChatChannel channel = new ChatChannel();
        channel.organisationId = me.organisationId;
        channel.kind = request.kind();
        channel.name = request.name().trim();
        setAddress(channel, request.address());
        channel.projectId = lock(project);
        channel.events = request.events() == null ? ChatEvent.defaults(project != null) : request.events();
        checkEvents(channel);
        channel.createdAt = Instant.now(clock);
        channel.persist();
        record(me, "chat.added", "Added the " + channel.kind.label() + " channel " + channel.name);
        return channel;
    }

    /** {@code project} is the one the request names, or null when it names none. */
    public ChatChannel update(Membership me, long channelId, UpdateChatChannelRequest request, Project project) {
        // The project's row before the channel's, as when a project is deleted and its channels with it.
        Long projectId = lock(project);
        ChatChannel channel = ChatChannel.<ChatChannel>find("id = ?1 and organisationId = ?2", channelId, me.organisationId)
                .withLock(LockModeType.PESSIMISTIC_WRITE).firstResult();
        if (channel == null) {
            throw ApiException.notFound("Chat channel");
        }
        boolean wasActive = channel.active;
        if (request.name() != null) {
            if (request.name().isBlank()) {
                throw ApiException.badRequest("chat_name_missing", "Give the channel a name");
            }
            channel.name = request.name().trim();
        }
        if (request.address() != null) {
            setAddress(channel, request.address());
        }
        if (request.clearProject()) {
            channel.projectId = null;
        } else if (projectId != null) {
            channel.projectId = projectId;
        }
        if (request.events() != null) {
            channel.events = request.events();
        }
        checkEvents(channel);
        if (request.active() != null) {
            channel.active = request.active();
        }
        if (channel.active && !wasActive) {
            checkUsable(channel);
            // It starts afresh. What was wrong before is found again with the next message, if it still is.
            channel.lastFailure = null;
            channel.sendAfter = null;
        }
        if (wasActive && !channel.active) {
            // Nothing from before the pause comes out when it ends.
            ChatMessage.delete("channelId", channel.id);
        }
        if (wasActive == channel.active) {
            record(me, "chat.changed", "Changed the " + channel.kind.label() + " channel " + channel.name);
        } else {
            record(me, channel.active ? "chat.resumed" : "chat.paused",
                    (channel.active ? "Resumed the " : "Paused the ") + channel.kind.label() + " channel " + channel.name);
        }
        return channel;
    }

    public void delete(Membership me, long channelId) {
        ChatChannel channel = in(me.organisationId, channelId);
        // The channel's row before its messages, as the job takes them.
        ChatChannel.delete("id", channel.id);
        ChatMessage.delete("channelId", channel.id);
        record(me, "chat.removed", "Removed the " + channel.kind.label() + " channel " + channel.name);
    }

    public static ChatChannel in(long organisationId, long channelId) {
        return ChatChannel.<ChatChannel>find("id = ?1 and organisationId = ?2", channelId, organisationId).firstResultOptional()
                .orElseThrow(() -> ApiException.notFound("Chat channel"));
    }

    public ChatChannelResponse toResponse(ChatChannel channel) {
        return toResponses(List.of(channel)).getFirst();
    }

    private static List<ChatChannelResponse> toResponses(List<ChatChannel> channels) {
        Set<Long> ids = channels.stream().map(c -> c.projectId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> names = new HashMap<>();
        if (!ids.isEmpty()) {
            Project.<Project>list("id in ?1", ids).forEach(p -> names.put(p.id, p.name));
        }
        return channels.stream().map(c -> new ChatChannelResponse(c.id, c.kind, c.name, c.addressEnd, c.projectId,
                names.get(c.projectId), c.events.stream().sorted().toList(), c.active, c.lastSuccessAt, c.lastFailureAt,
                c.lastFailure)).toList();
    }

    private void setAddress(ChatChannel channel, String typed) {
        // The message says what is expected and not what was typed: that may be a working address with a slip in it.
        URI address = addresses.check(channel.kind, typed.trim()).orElseThrow(() -> ApiException.badRequest("invalid_chat_address",
                switch (channel.kind) {
                    case SLACK -> "A Slack address looks like https://hooks.slack.com/services/T…/B…/…";
                    case DISCORD -> "A Discord address looks like https://discord.com/api/webhooks/…/…";
                    case MATTERMOST -> "A Mattermost address looks like https://chat.example.com/hooks/…, on a host this server knows";
                }));
        String text = address.toString();
        channel.address = addresses.seal(address);
        channel.addressEnd = text.substring(text.length() - 4);
        // Whatever was wrong was wrong with the old one.
        channel.lastFailure = null;
        channel.sendAfter = null;
    }

    /** A week of time belongs to no project, so a channel for one project would never hear of it. */
    private static void checkEvents(ChatChannel channel) {
        if (channel.projectId != null && channel.events.contains(ChatEvent.TIMESHEET_SUBMITTED)) {
            throw ApiException.badRequest("week_without_project", "Submitted weeks belong to no project. Only a channel for all projects hears about them.");
        }
    }

    /** Switching on a channel that is certain to be switched off again by its next message helps nobody. */
    private void checkUsable(ChatChannel channel) {
        boolean usable;
        try {
            usable = addresses.check(channel.kind, addresses.open(channel.address)).isPresent();
        } catch (IllegalArgumentException e) {
            usable = false;
        }
        if (!usable) {
            throw ApiException.conflict("chat_address_needed", "The stored address can't be used any more. Enter it again.");
        }
    }

    private static Long lock(Project project) {
        return project == null ? null : Project.locked(project.id).id;
    }

    /** For the team's activity log, without the address. */
    private void record(Membership me, String action, String summary) {
        activity.record(me.organisationId, null, null, me.userId, action, summary);
    }
}
