package com.projectplanner.chat;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

/** The events of a channel in one column, as "TASK_DONE,SCHEDULE". */
@Converter
public class ChatEventsConverter implements AttributeConverter<Set<ChatEvent>, String> {

    @Override
    public String convertToDatabaseColumn(Set<ChatEvent> events) {
        return events.stream().sorted().map(Enum::name).collect(Collectors.joining(","));
    }

    @Override
    public Set<ChatEvent> convertToEntityAttribute(String column) {
        Set<ChatEvent> events = EnumSet.noneOf(ChatEvent.class);
        Arrays.stream(column.split(",")).filter(name -> !name.isEmpty()).map(ChatEvent::valueOf).forEach(events::add);
        return events;
    }
}
