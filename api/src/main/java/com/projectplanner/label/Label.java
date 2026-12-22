package com.projectplanner.label;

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
import java.util.Locale;

/** A label of an organisation, the same one in all of its projects. */
@Entity
@Table(name = "labels")
public class Label extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "organisation_id", nullable = false)
    public Long organisationId;

    @Column(nullable = false)
    public String name;

    /** {@link #keyOf} the name, unique within the organisation. */
    @Column(name = "name_key", nullable = false)
    public String nameKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    public LabelColor color = LabelColor.GREY;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;

    public void setName(String name) {
        this.name = tidy(name);
        this.nameKey = keyOf(name);
    }

    /** The name without space around it, and with single spaces inside: nobody sees the difference on a chip. */
    static String tidy(String name) {
        return name.trim().replaceAll("\\s+", " ");
    }

    /** What two names must not share: "Bug" and " bug " are the same label. */
    static String keyOf(String name) {
        return tidy(name).toLowerCase(Locale.ROOT);
    }
}
