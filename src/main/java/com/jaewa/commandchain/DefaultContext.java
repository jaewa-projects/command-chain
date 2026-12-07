package com.jaewa.commandchain;

import java.util.HashMap;
import java.util.Map;

/**
 * Default implementation of the {@link Context} interface.
 * It supports variable storage in a map and hierarchical context through a parent context.
 */
public class DefaultContext implements Context {

    private final Map<String, Object> variables = new HashMap<>();
    private boolean interrupted = false;
    private Context parent;

    /**
     * Creates a new empty DefaultContext.
     */
    public DefaultContext(){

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
        variables.put(variableName, value);
    }

    @Override
    public <E> E get(String variableName, Class<E> type) {
        if(variables.containsKey(variableName)) {
            return type.cast(variables.get(variableName));
        }else if(parent != null){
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
