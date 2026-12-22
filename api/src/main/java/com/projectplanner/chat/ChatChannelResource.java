package com.projectplanner.chat;

import com.projectplanner.chat.ChatChannelDtos.ChatChannelResponse;
import com.projectplanner.chat.ChatChannelDtos.ChatChannelsResponse;
import com.projectplanner.chat.ChatChannelDtos.ChatTestResponse;
import com.projectplanner.chat.ChatChannelDtos.CreateChatChannelRequest;
import com.projectplanner.chat.ChatChannelDtos.UpdateChatChannelRequest;
import com.projectplanner.common.Fails;
import com.projectplanner.org.Membership;
import com.projectplanner.org.OrgAccess;
import com.projectplanner.project.Project;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.security.Authenticated;
import jakarta.transaction.Transactional;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.jboss.resteasy.reactive.ResponseStatus;

/** The chat channels of an organisation, for its owners and managers. */
@Path("/api/orgs/{orgId}/chat-channels")
@Authenticated
@Tag(name = "Chat channels")
public class ChatChannelResource {

    private final OrgAccess access;
    private final ChatChannelService channels;
    private final ChatAddresses addresses;
    private final ChatDispatcher dispatcher;

    public ChatChannelResource(OrgAccess access, ChatChannelService channels, ChatAddresses addresses, ChatDispatcher dispatcher) {
        this.access = access;
        this.channels = channels;
        this.addresses = addresses;
        this.dispatcher = dispatcher;
    }

    @GET
    @Operation(summary = "List the chat channels",
            description = "For owners and managers, with the kinds of chat this server can post to. The address of a webhook is "
                    + "never given out, only its last four characters.")
    public ChatChannelsResponse list(@PathParam("orgId") long orgId) {
        access.manager(orgId);
        return new ChatChannelsResponse(addresses.offered(), channels.list(orgId));
    }

    @POST
    @Transactional
    @ResponseStatus(201)
    @Operation(summary = "Add a chat channel",
            description = "For owners and managers. Takes the address of an incoming webhook of Slack, Discord or, on a server "
                    + "set up for it, Mattermost. Nothing is sent by adding it. Without events it hears about everything but the "
                    + "money budget, whose message names the amount to everybody in the channel.")
    @Fails(status = 400, code = "invalid_chat_address", when = "the address is not a webhook of that kind of chat, on a host this server calls")
    @Fails(status = 400, code = "chat_kind_off", when = "the server is not set up for that kind of chat")
    @Fails(status = 400, code = "week_without_project", when = "a channel for one project asks for submitted weeks")
    @Fails(status = 409, code = "too_many_channels", when = "the organisation has twenty channels")
    public ChatChannelResponse create(@PathParam("orgId") long orgId, @Valid @NotNull CreateChatChannelRequest request) {
        Membership me = access.manager(orgId);
        return channels.toResponse(channels.create(me, request, projectIn(orgId, request.projectId())));
    }

    @PATCH
    @Path("/{channelId}")
    @Transactional
    @Operation(summary = "Change, pause or resume a chat channel",
            description = "For owners and managers. The address only has to be sent to change it. Messages that wait are sent by the "
                    + "new settings, and dropped when the channel is paused.")
    @Fails(status = 400, code = "chat_name_missing", when = "the name is blank")
    @Fails(status = 400, code = "invalid_chat_address", when = "the address is not a webhook of that kind of chat, on a host this server calls")
    @Fails(status = 400, code = "week_without_project", when = "a channel for one project asks for submitted weeks")
    @Fails(status = 409, code = "chat_address_needed", when = "the channel is resumed and its stored address can no longer be used")
    public ChatChannelResponse update(@PathParam("orgId") long orgId, @PathParam("channelId") long channelId,
                                      @Valid @NotNull UpdateChatChannelRequest request) {
        Membership me = access.manager(orgId);
        return channels.toResponse(channels.update(me, channelId, request, projectIn(orgId, request.projectId())));
    }

    @DELETE
    @Path("/{channelId}")
    @Transactional
    @ResponseStatus(204)
    @Operation(summary = "Remove a chat channel", description = "For owners and managers. Messages that wait are not sent.")
    public void delete(@PathParam("orgId") long orgId, @PathParam("channelId") long channelId) {
        channels.delete(access.manager(orgId), channelId);
    }

    /** Not transactional: the call to the chat can take seconds, and no transaction is held open for it. */
    @POST
    @Path("/{channelId}/test")
    @Operation(summary = "Send a test message",
            description = "For owners and managers. Sends a fixed sentence now and says whether the chat took it. The channel in the "
                    + "answer has the reason when it did not. Works for a channel that is off, and does not switch it on.")
    @Fails(status = 429, code = "chat_busy", when = "the chat asked for a pause, or several tests are running")
    @ResponseStatus(200)
    public ChatTestResponse test(@PathParam("orgId") long orgId, @PathParam("channelId") long channelId) {
        ChatChannel channel = QuarkusTransaction.requiringNew().call(() -> {
            access.manager(orgId);
            return ChatChannelService.in(orgId, channelId);
        });
        boolean delivered = dispatcher.test(channel);
        return QuarkusTransaction.requiringNew().call(() ->
                new ChatTestResponse(delivered, channels.toResponse(ChatChannelService.in(orgId, channelId))));
    }

    private Project projectIn(long orgId, Long projectId) {
        return projectId == null ? null : access.projectIn(orgId, projectId);
    }
}
