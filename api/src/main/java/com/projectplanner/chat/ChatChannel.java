package com.projectplanner.chat;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/** A channel of a team chat that the app posts to. */
@Entity
@Table(name = "chat_channels")
public class ChatChannel extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "organisation_id", nullable = false)
    public Long organisationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    public ChatKind kind;

    @Column(nullable = false)
    public String name;

    /** The address of the webhook, sealed by {@link ChatAddresses}. Whoever has it can post, so it never leaves the server. */
    @Column(nullable = false)
    public String address;

    /** The last four characters of the address, to tell one from another. */
    @Column(name = "address_end", nullable = false)
    public String addressEnd;

    /** The one project the channel hears about, or null for all of them. */
    @Column(name = "project_id")
    public Long projectId;

    @Convert(converter = ChatEventsConverter.class)
    @Column(nullable = false)
    public Set<ChatEvent> events;

    @Column(nullable = false)
    public boolean active = true;

    /** Nothing is sent before this, because the chat asked for a pause or did not answer. */
    @Column(name = "send_after")
    public Instant sendAfter;

    @Column(name = "last_success_at")
    public Instant lastSuccessAt;

    @Column(name = "last_failure_at")
    public Instant lastFailureAt;

    /** Why the last message did not arrive; null again after one that did. */
    @Enumerated(EnumType.STRING)
    @Column(name = "last_failure")
    public ChatFailure lastFailure;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;

    /** Whether the channel hears about this, asked when a line is written and again before it is sent. */
    boolean wants(ChatEvent event, Long aboutProject) {
        return active && events.contains(event) && (projectId == null || Objects.equals(projectId, aboutProject));
    }
}
