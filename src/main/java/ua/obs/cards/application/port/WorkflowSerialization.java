package ua.obs.cards.application.port;

public interface WorkflowSerialization {
    String write(Object value);

    <T> T read(String serialized, Class<T> type);
}
