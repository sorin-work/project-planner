package com.projectplanner.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Set;

public final class ChatChannelDtos {

    private ChatChannelDtos() {
    }

    /**
     * @param projectId the one project the channel hears about; without it, all of them
     * @param events    without it, everything but the money budget
     */
    public record CreateChatChannelRequest(
            @NotNull ChatKind kind,
            @NotBlank @Size(max = 80) String name,
            @NotBlank @Size(max = 500) String address,
            Long projectId,
            @Size(min = 1) Set<ChatEvent> events) {

        /** Without the address, which a record would print. */
        @Override
        public String toString() {
            return "CreateChatChannelRequest[" + kind + "]";
        }
    }

    /** Only what is sent changes. {@code clearProject} makes it a channel for all projects. */
    public record UpdateChatChannelRequest(
            @Size(min = 1, max = 80) String name,
            @Size(min = 1, max = 500) String address,
            Long projectId,
            boolean clearProject,
            @Size(min = 1) Set<ChatEvent> events,
            Boolean active) {

        /** Without the address, which a record would print. */
        @Override
        public String toString() {
            return "UpdateChatChannelRequest[]";
        }
    }

    /** @param kinds the kinds of chat this server can post to */
    public record ChatChannelsResponse(List<ChatKind> kinds, List<ChatChannelResponse> channels) {
    }

    /**
     * @param addressEnd  the last four characters of the address, all of it that is ever given out
     * @param lastFailure why the last message did not arrive, left out when it did
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChatChannelResponse(long id, ChatKind kind, String name, String addressEnd, Long projectId, String projectName,
                                      List<ChatEvent> events, boolean active, Instant lastSuccessAt, Instant lastFailureAt,
                                      ChatFailure lastFailure) {
    }

    /** @param channel as it is after the test, which switches it off when its address no longer works */
    public record ChatTestResponse(boolean delivered, ChatChannelResponse channel) {
    }
}
