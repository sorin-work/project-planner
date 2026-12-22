package com.projectplanner.chat;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** A line that waits to be posted to one channel. It is removed once it is sent or given up. */
@Entity
@Table(name = "chat_messages")
public class ChatMessage extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "channel_id", nullable = false)
    public Long channelId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    public ChatEvent event;

    @Column(name = "project_id")
    public Long projectId;

    /** What happened, as plain text with whatever people typed in it. {@link ChatText} makes it safe for each chat. */
    @Column(nullable = false)
    public String body;

    /** The page of the web app it is about, such as "/projects/7/overview?org=3". */
    @Column(nullable = false)
    public String page;

    @Column(nullable = false)
    public int attempts;

    /** A run of the job has taken the message on until then, under {@link #claimToken}. */
    @Column(name = "claimed_until")
    public Instant claimedUntil;

    @Column(name = "claim_token")
    public String claimToken;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;
}
