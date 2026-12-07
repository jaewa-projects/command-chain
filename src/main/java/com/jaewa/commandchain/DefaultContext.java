package com.jaewa.commandchain;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Default implementation of the {@link Context} interface.
 * It supports variable storage in a map and hierarchical context through a parent context.
 * <p>
 * The context is thread-safe: commands of a chain run on pool threads and asynchronous
 * commands may read or write it from their own callbacks, while {@link #interrupt()} is
 * typically called from yet another thread.
 */
public class DefaultContext implements Context {

    /**
     * Stands in for {@code null} values, which {@link ConcurrentHashMap} does not accept.
     */
    private static final Object NULL_VALUE = new Object();

    private final Map<String, Object> variables = new ConcurrentHashMap<>();
    private volatile boolean interrupted = false;
    private final Context parent;

    /**
     * Creates a new empty DefaultContext.
     */
    public DefaultContext(){
        this.parent = null;
    }

    /**
     * Creates a new DefaultContext with a parent context.
     *
     * @param parent the parent context to delegate to
     */
    DefaultContext(Context parent){
        this.parent = parent;
    }

    @Override
    public void set(String variableName, Object value) {
        variables.put(variableName, value == null ? NULL_VALUE : value);
    }

    @Override
    public <E> E get(String variableName, Class<E> type) {
        Object value = variables.get(variableName);
        if (value != null) {
            return value == NULL_VALUE ? null : type.cast(value);
        } else if (parent != null) {
            return parent.get(variableName, type);
        }
        return null;
    }

    @Override
    public boolean isInterrupted() {
        return interrupted || (parent != null && parent.isInterrupted());
    }

    /**
     * Marks the current context as interrupted.
     * <p>
     * The interruption propagates up through the scopes created by the executors, so the whole
     * running chain stops, but never into the root context passed to
     * {@link CommandExecutor#start(Context)}: that context belongs to the caller and must stay
     * reusable. Child scopes see the interruption through {@link #isInterrupted()}.
     */
    @Override
    public void interrupt() {
        interrupted = true;
        if (parent instanceof DefaultContext && !((DefaultContext) parent).isRoot()) {
            parent.interrupt();
        }
    }

    private boolean isRoot() {
        return parent == null;
    }

}
