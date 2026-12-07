package com.jaewa.commandchain;

import java.util.concurrent.CompletableFuture;

/**
 * Abstract base class for loop implementations.
 * It manages the loop executor and provides the framework for iterative execution.
 */
public abstract class AbstractLoop implements Loop, CommandBlock {
    private final String varName;
    /**
     * The executor used to run the commands within the loop.
     */
    protected CommandExecutor loopExecutor;

    /**
     * Creates a new AbstractLoop.
     *
     * @param varName the name of the variable to store this loop instance in the context
     */
    protected AbstractLoop(String varName) {
        this.varName = varName;
        loopExecutor = new CommandExecutor();
    }

    @Override
    public final void init(Context ctx) {
        if (varName != null) {
            ctx.set(varName, this);
        }
        init();
    }

    /**
     * Initializes the loop state.
     */
    protected abstract void init();

    @Override
    public void add(AsyncCommand cmd) {
        loopExecutor.add(cmd);
    }

    @Override
    public void execute(Context ctx, CommandChain chain) {
        init(ctx);
        doIteration(ctx, chain);
    }

    private void doIteration(Context ctx, CommandChain chain) {
        while (hasNext()) {
            CompletableFuture<Void> iteration = loopExecutor.start(ctx);
            if (iteration.isDone() && !iteration.isCompletedExceptionally()) {
                // The body completed synchronously (e.g. an empty body): iterate in place.
                // Chaining with thenRun here would recurse once per iteration and
                // eventually overflow the stack.
                next();
                continue;
            }
            iteration
                    .thenRun(() -> {
                        next();
                        doIteration(ctx, chain);
                    })
                    .exceptionally(e -> {
                        chain.fail(Commands.unwrap(e));
                        return null;
                    });
            return;
        }
        chain.next();
    }

    @Override
    public CommandExecutor getBlockCommandExecutor() {
        return loopExecutor;
    }
}
