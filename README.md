# Jaewa Command Chain

A lightweight Java 11+ library to orchestrate complex algorithms as a **sequence of asynchronous steps**.

Each step (a *command*) decides by itself when it is finished: it tells the chain to move on by calling `chain.next()`, or reports a problem with `chain.fail(error)`. Between those two moments no thread is blocked waiting for it, so a step can wait for an HTTP response, a timer, a message or a user action as naturally as it runs a computation.

On top of this simple contract the library offers a fluent builder with loops, conditional branches, try/catch/finally blocks, scoped variables, timeouts, failure handlers and dynamic commands.

```java
CommandExecutor.pipelineBuilder()
    .exec(ctx -> ctx.set("orderId", 42))                          // a synchronous step
    .exec((ctx, chain) -> orders.load(ctx.get("orderId", Integer.class))
            .whenComplete((order, error) -> {                     // an asynchronous step
                if (error != null) {
                    chain.fail(error);
                } else {
                    ctx.set("order", order);
                    chain.next();
                }
            }))
    .exec(ctx -> System.out.println("Loaded " + ctx.get("order", Order.class)))
    .build()
    .start(new DefaultContext());
```

---

## Table of Contents

1. [Installation](#1-installation)
2. [Quick Start](#2-quick-start)
3. [Core Concepts](#3-core-concepts)
4. [Writing Commands](#4-writing-commands)
5. [Building Chains](#5-building-chains)
6. [Running a Chain and Reading Results](#6-running-a-chain-and-reading-results)
7. [Context and Scopes](#7-context-and-scopes)
8. [Control Flow: Loops and Branches](#8-control-flow-loops-and-branches)
9. [Error Handling](#9-error-handling)
10. [Timeouts and Interruption](#10-timeouts-and-interruption)
11. [Dynamic Commands and Continuous Mode](#11-dynamic-commands-and-continuous-mode)
12. [Command Decorators Reference](#12-command-decorators-reference)
13. [Threads, Executors and Swing](#13-threads-executors-and-swing)
14. [Logging](#14-logging)
15. [Using the API Without the Builder](#15-using-the-api-without-the-builder)
16. [A Complete Example](#16-a-complete-example)
17. [Pitfalls and Best Practices](#17-pitfalls-and-best-practices)
18. [License](#18-license)

---

## 1. Installation

The library requires **Java 11 or newer**.

Maven:

```xml
<dependency>
    <groupId>com.jaewa</groupId>
    <artifactId>command-chain</artifactId>
    <version>1.3.0</version>
</dependency>
```

Gradle:

```groovy
implementation 'com.jaewa:command-chain:1.3.0'
```

The library depends on `commons-lang3` and on the **SLF4J API**. To see its log messages, add an SLF4J binding of your choice (Logback, `slf4j-simple`, Log4j 2, ...). Without a binding the library works the same, it just does not log.

---

## 2. Quick Start

The following program is complete: copy it, run it, and read the comments.

It models a small workflow: load a user from a (simulated) remote service, check that the user is active, and greet them. The remote call is asynchronous, so the second step only starts when the response arrives.

```java
import com.jaewa.commandchain.CommandExecutor;
import com.jaewa.commandchain.DefaultContext;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public class QuickStart {

    record User(String name, boolean active) { }

    // A fake remote service: answers after 200 ms on another thread.
    static CompletableFuture<User> fetchUser(int id) {
        return CompletableFuture.supplyAsync(() -> new User("Ada", true),
                CompletableFuture.delayedExecutor(200, TimeUnit.MILLISECONDS));
    }

    public static void main(String[] args) throws Exception {
        CommandExecutor executor = CommandExecutor.pipelineBuilder()
                // Step 1 - synchronous: just store the input in the context.
                .exec(ctx -> ctx.set("userId", 7))

                // Step 2 - asynchronous: the chain waits until next() or fail() is called.
                .exec((ctx, chain) -> fetchUser(ctx.get("userId", Integer.class))
                        .whenComplete((user, error) -> {
                            if (error != null) {
                                chain.fail(error);       // the chain stops with this error
                            } else {
                                ctx.set("user", user);
                                chain.next();            // the chain moves to step 3
                            }
                        }))

                // Step 3 - synchronous: throwing an exception fails the chain.
                .exec(ctx -> {
                    User user = ctx.get("user", User.class);
                    if (!user.active()) {
                        throw new IllegalStateException(user.name() + " is not active");
                    }
                })

                // Step 4 - synchronous.
                .exec(ctx -> System.out.println("Hello, " + ctx.get("user", User.class).name() + "!"))
                .build();

        // start() returns immediately with a CompletableFuture.
        // Here we block on it only because main() would otherwise exit.
        executor.start(new DefaultContext()).get(5, TimeUnit.SECONDS);
        System.out.println("Done");
    }
}
```

Output:

```
Hello, Ada!
Done
```

(The example uses a `record`, which needs Java 16+; with Java 11 use a small class instead.)

What happened:

1. `pipelineBuilder()` creates a builder; every `exec(...)` appends a step; `build()` returns a `CommandExecutor`.
2. `start(context)` runs the steps **one after the other**, each on a thread of the library's pool, and returns a `CompletableFuture<Void>` that completes when the last step is done, or completes exceptionally when a step fails.
3. Steps exchange data through the `Context`, a map of named variables.

---

## 3. Core Concepts

### 3.1 The command contract

Everything in the library is built on one interface:

```java
@FunctionalInterface
public interface AsyncCommand {
    void execute(Context ctx, CommandChain chain);
}
```

When the executor runs a command it passes two objects:

- the **`Context`**, where the command reads its inputs and writes its outputs;
- the **`CommandChain`**, the "remote control" of the execution:

| Method | Meaning |
|---|---|
| `chain.next()` | "I am done": the executor runs the next command. |
| `chain.fail(Throwable)` | "I failed": the error is handed to the failure handling (see [Error Handling](#9-error-handling)). |
| `chain.add(AsyncCommand)` | Appends a new command to the executor while it runs (see [Dynamic Commands](#11-dynamic-commands-and-continuous-mode)). |

The executor **waits for `next()` or `fail()` without blocking any thread**: the command may return from `execute` immediately and call `next()` much later, from any thread (a callback, a timer, another library's thread...). This is what makes the library asynchronous.

Three rules keep the execution consistent:

1. **Call `next()` or `fail()` exactly once.** Further calls from the same command are ignored (and logged at `ERROR`). If a command never calls either of them, the chain waits forever: use [`withTimeout`](#101-timeouts) when that can happen.
2. **Only the active command can drive the chain.** Once a command has called `next()`/`fail()`, it is no longer active: late callbacks calling `next()`, `fail()` or `add()` on its chain are ignored. A slow callback can never push the chain forward twice.
3. **Exceptions thrown by `execute` are failures.** The executor catches anything a command throws (errors included) and treats it like `chain.fail(...)`.

```java
AsyncCommand careless = (ctx, chain) -> {
    chain.next();                                   // the chain moves on
    chain.next();                                   // ignored: already called
    chain.fail(new RuntimeException("late error")); // ignored: already called
};
```

### 3.2 Synchronous commands

Most steps are plain synchronous code. For them there is `Command`:

```java
@FunctionalInterface
public interface Command {
    void execute(Context ctx) throws Exception;
}
```

A `Command` does not see the chain: when `execute` returns, the chain moves on; when it throws, the chain fails. It may throw checked exceptions.

The builder method `exec(...)` accepts both: Java picks the right overload from the number of lambda parameters.

```java
builder.exec(ctx -> doSomething(ctx));                        // Command: 1 parameter
builder.exec((ctx, chain) -> doSomethingAsync(ctx, chain));   // AsyncCommand: 2 parameters
```

### 3.3 The executor and its command source

A `CommandExecutor` holds the commands and runs them. Where the commands are kept depends on its **command source**:

| Builder | Source | Behavior | Typical use |
|---|---|---|---|
| `CommandExecutor.pipelineBuilder()` | `CommandPipeline` | Commands stay in the executor: every `start()` runs the whole sequence again. | Reusable algorithms. |
| `CommandExecutor.queueBuilder()` | `CommandQueue` | Each command is removed once executed: a second `start()` runs only what has been added since. | Job queues, background workers. |

The executor runs **one execution at a time**: calling `start()` while a previous execution is still running throws `IllegalStateException`. Once the returned future completes, the executor can be started again.

### 3.4 Threads

Each command is dispatched to a thread of a shared pool (see [Threads, Executors and Swing](#13-threads-executors-and-swing)). Commands of one execution never overlap: command *N+1* starts only after command *N* called `next()`. The library guarantees that what a command wrote before calling `next()` is visible to the following commands, whichever threads they run on.

---

## 4. Writing Commands

### 4.1 Synchronous steps

```java
CommandExecutor.pipelineBuilder()
    .exec(ctx -> ctx.set("input", Files.readString(Path.of("data.txt")))) // checked exceptions are fine
    .exec(ctx -> ctx.set("words", ctx.get("input", String.class).split("\\s+").length))
    .exec(ctx -> System.out.println("Words: " + ctx.get("words", Integer.class)))
    .build();
```

If `Files.readString` throws an `IOException`, the chain fails with it and the following steps do not run.

### 4.2 Steps backed by a `CompletableFuture`

Call `next()`/`fail()` from the future's completion callback:

```java
.exec((ctx, chain) -> weatherService.forecast("Florence")
        .whenComplete((forecast, error) -> {
            if (error != null) {
                chain.fail(error);
            } else {
                ctx.set("forecast", forecast);
                chain.next();
            }
        }))
```

Use `whenComplete` or `handle` **directly on the service's future**. Avoid `thenAccept(...).exceptionally(...)`: on a dependent stage the error arrives wrapped in a `CompletionException`, and `doCatch(SomeException.class)` would not match the wrapper. (The library itself unwraps `CompletionException` where it can, but it cannot know what you pass to `fail`.)

If you do not need the result, `Commands.async(future)` builds the command for you:

```java
import static com.jaewa.commandchain.Commands.async;

.exec(async(cache.warmUp()))   // next() when the future completes, fail(e) if it fails
```

Note that the future passed to `async(future)` is created **when the chain is built**, not when the step runs: the work starts immediately, and the step only waits for it. Re-running a pipeline waits on the same, already completed, future. When the work must start at that point of the chain, create the future inside an `AsyncCommand`, as in the previous example.

### 4.3 Steps backed by callbacks or events

Any callback-based API works the same way: pass `chain` into the callback.

```java
.exec((ctx, chain) -> messageBus.subscribeOnce("payment-confirmed", message -> {
    ctx.set("paymentId", message.id());
    chain.next();
}))
```

### 4.4 Waiting without blocking a thread

To pause a chain, schedule `next()` instead of calling `Thread.sleep`:

```java
ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

CommandExecutor.pipelineBuilder()
    .exec(ctx -> System.out.println("Reminder in 2 seconds..."))
    .exec((ctx, chain) -> scheduler.schedule(chain::next, 2, TimeUnit.SECONDS))
    .exec(ctx -> System.out.println("Time to stretch!"))
    .build();
```

During the two seconds no thread of the library is busy.

### 4.5 Checked exceptions in an `AsyncCommand`

`AsyncCommand.execute` declares no checked exceptions. Catch them and fail the chain, or move the code to a `Command`:

```java
.exec((ctx, chain) -> {
    try {
        ctx.set("config", Files.readString(Path.of("app.conf")));
        chain.next();
    } catch (IOException e) {
        chain.fail(e);
    }
})
```

Unchecked exceptions and errors need no `try`: the executor catches them and fails the chain.

### 4.6 Reusable commands

Commands are ordinary objects: give the important ones a name and a class of their own.

```java
public class SendEmail implements AsyncCommand {

    private final MailClient mailClient;

    public SendEmail(MailClient mailClient) {
        this.mailClient = mailClient;
    }

    @Override
    public void execute(Context ctx, CommandChain chain) {
        String to = ctx.get("email", String.class);
        mailClient.sendAsync(to, "Welcome!").whenComplete((receipt, error) -> {
            if (error != null) {
                chain.fail(error);
            } else {
                chain.next();
            }
        });
    }

    @Override
    public String toString() {
        return "SendEmail";   // shown in the executor's debug logs
    }
}
```

```java
CommandExecutor.pipelineBuilder()
    .exec(ctx -> ctx.set("email", "ada@example.com"))
    .exec(new SendEmail(mailClient))
    .build();
```

### 4.7 A note on lambdas and overloads

`exec(...)` distinguishes `Command` and `AsyncCommand` by the number of parameters, so lambdas need no cast there. Some decorators, however, are also overloaded for `FailureHandler` (a one-parameter lambda taking a `Throwable`). With them, a one-parameter lambda is ambiguous and needs a cast:

```java
Commands.async((Command) ctx -> ctx.set("ready", true));
Commands.onEventQueue((Command) ctx -> statusLabel.setText("Ready"));
```

---

## 5. Building Chains

### 5.1 The fluent builder

| Method | Description |
|---|---|
| `exec(Command)` / `exec(AsyncCommand)` | Appends a step. A `CommandExecutor` is itself an `AsyncCommand`, so it can be passed too. |
| `wireTap(Runnable)` | Runs a side effect in parallel; the chain does not wait for it. |
| `wireTap(Function<Context,T>, Consumer<T>)` | Extracts a value now, consumes it in parallel. |
| `loop(AbstractLoop)` ... `end()` | Repeats the enclosed steps. See [Loops](#81-loops). |
| `choice()` `.when(...)` ... `.end()` `.otherwise()` ... `.end()` `.end()` | Runs the first branch whose condition holds. See [Choice](#82-choice). |
| `doTry()` ... `doCatch(Type)` ... `doFinally()` ... `end()` | Structured error handling. See [try/catch/finally](#94-try--catch--finally). |
| `onFailure(...)` | Sets the failure handler of the executor (or block) being built. See [onFailure](#93-the-onfailure-handler). |
| `build()` | Returns the `CommandExecutor`. |

Blocks nest: `end()` closes the innermost open block and returns to its parent. Indenting the builder code like the blocks makes long chains easy to read:

```java
CommandExecutor.pipelineBuilder()
    .exec(ctx -> ctx.set("total", 0))
    .loop(new ForLoop<Integer>("i", () -> 1, i -> i <= 3, i -> i + 1))
        .choice()
            .when(ctx -> (Integer) ctx.get("i", ForLoop.class).getValue() % 2 == 0)
                .exec(ctx -> System.out.println("even"))
            .end()
            .otherwise()
                .exec(ctx -> System.out.println("odd"))
            .end()
        .end()
    .end()
    .build();
```

### 5.2 Wire taps: side effects that do not slow the chain

`wireTap` starts a task on another thread and moves on immediately. It is meant for logging, metrics, notifications: anything the algorithm does not depend on.

```java
CommandExecutor.pipelineBuilder()
    .exec(ctx -> ctx.set("orderId", "A-1001"))
    .wireTap(() -> metrics.increment("orders.received"))
    .wireTap(ctx -> ctx.get("orderId", String.class), id -> audit.log("processing " + id))
    .exec(ctx -> ctx.set("orderId", "changed"))
    .build();
```

With the two-argument form, the value is extracted **before** the chain moves on: in the example the audit log receives `A-1001`, even if the next step changes the variable while the consumer is still running.

A failure inside the side effect does not affect the chain (it is reported by the pool thread's uncaught exception handler). A failure in the extractor function, instead, fails the chain, because it runs as part of the step.

### 5.3 Sub-chains

Because a `CommandExecutor` is an `AsyncCommand`, a chain can be used as a step of another chain, like a function call:

```java
CommandExecutor validateAddress = CommandExecutor.pipelineBuilder()
    .exec(ctx -> requireNonBlank(ctx.get("street", String.class)))
    .exec(ctx -> requireNonBlank(ctx.get("city", String.class)))
    .build();

CommandExecutor register = CommandExecutor.pipelineBuilder()
    .exec(ctx -> {
        ctx.set("street", "Via Roma 1");
        ctx.set("city", "Firenze");
    })
    .exec(validateAddress)            // runs the whole sub-chain, then continues
    .exec(ctx -> System.out.println("Address is valid"))
    .build();
```

The sub-chain reads the variables of the caller, but runs in its own scope: variables it sets are not visible to the caller afterwards (see [Context and Scopes](#7-context-and-scopes)). If the sub-chain fails, the step fails with the same error.

Since an executor runs one execution at a time, a sub-chain instance cannot run in two places concurrently: if it is already running when a chain reaches it, that chain fails with `IllegalStateException`. Sequential reuse is fine.

---

## 6. Running a Chain and Reading Results

### 6.1 `start()` and the returned future

```java
CompletableFuture<Void> done = executor.start(new DefaultContext());
```

`start` returns immediately. The future:

- **completes normally** when the last step has called `next()`;
- **completes exceptionally** when a failure is not handled (no `onFailure` recovery, no matching `doCatch`), or when the execution is [interrupted](#102-interruption).

Consume it asynchronously...

```java
executor.start(new DefaultContext()).whenComplete((ignored, error) -> {
    if (error == null) {
        System.out.println("Chain finished successfully");
    } else {
        System.err.println("Chain failed: " + error);   // the original exception
    }
});
```

...or block on it where blocking is acceptable (tests, `main`, batch jobs):

```java
try {
    executor.start(new DefaultContext()).get(30, TimeUnit.SECONDS);
} catch (ExecutionException e) {
    Throwable cause = e.getCause();   // the original exception
}
```

How the original error reaches you depends on how you consume the future:

| You use | You receive |
|---|---|
| `whenComplete`, `handle`, `exceptionally` **on the returned future** | the original exception |
| `get()` | an `ExecutionException`; the original is `getCause()` |
| `join()` | a `CompletionException`; the original is `getCause()` |
| a callback on a **dependent stage** (`future.thenRun(...).exceptionally(...)`) | a `CompletionException`; the original is `getCause()` |

### 6.2 Getting results out of a chain

When `start(ctx)` begins, the executor creates a **new scope** on top of `ctx` (see [Context and Scopes](#7-context-and-scopes)). Commands can read everything in `ctx`, but what they `set` goes into that new scope, **not** into `ctx`. So this does not work:

```java
DefaultContext ctx = new DefaultContext();
executor.start(ctx).get();
ctx.get("result", Integer.class);   // null! The result was stored in the executor's scope.
```

There are two good ways to get results.

**Pass a result holder in.** Put a mutable object in the context before starting; the commands fill it:

```java
public class Report {
    private final List<String> lines = new ArrayList<>();
    public void add(String line) { lines.add(line); }
    public List<String> lines() { return lines; }
}

Report report = new Report();
DefaultContext ctx = new DefaultContext();
ctx.set("report", report);

CommandExecutor.pipelineBuilder()
    .exec(c -> c.get("report", Report.class).add("step 1 ok"))
    .exec(c -> c.get("report", Report.class).add("step 2 ok"))
    .build()
    .start(ctx)
    .get(5, TimeUnit.SECONDS);

System.out.println(report.lines());   // [step 1 ok, step 2 ok]
```

This also works for results produced inside loops, branches and sub-chains, because every scope can read (and mutate) the holder.

**Read the executor's scope after completion.** `getCurrentContext()` returns the scope of the last execution:

```java
executor.start(new DefaultContext()).get(5, TimeUnit.SECONDS);
Integer result = executor.getCurrentContext().get("result", Integer.class);
```

This only sees variables set by top-level steps (not those set inside blocks), and it is replaced by the next `start()`.

### 6.3 Re-running

A pipeline executor can be started again once the previous execution completed. Each run gets a fresh scope, so variables of the previous run are gone; the context you pass in is never modified, so it can be reused too.

```java
CommandExecutor greet = CommandExecutor.pipelineBuilder()
    .exec(ctx -> System.out.println("Hello " + ctx.get("name", String.class)))
    .build();

DefaultContext ada = new DefaultContext();
ada.set("name", "Ada");
DefaultContext alan = new DefaultContext();
alan.set("name", "Alan");

greet.start(ada).get(5, TimeUnit.SECONDS);    // Hello Ada
greet.start(alan).get(5, TimeUnit.SECONDS);   // Hello Alan
```

---

## 7. Context and Scopes

### 7.1 The context API

| Method | Description |
|---|---|
| `set(name, value)` | Stores a value (also `null`) in the current scope. |
| `get(name, Type.class)` | Looks the name up in the current scope, then in the enclosing ones. Returns `null` if it is nowhere. Throws `ClassCastException` if the value is not of the requested type. |
| `interrupt()` / `isInterrupted()` | See [Interruption](#102-interruption). |

`DefaultContext` is the implementation to pass to `start()`. It is thread-safe.

### 7.2 Scopes

Contexts are hierarchical, like variable scopes in a programming language. A new scope, child of the current one, is created:

| When | Scope |
|---|---|
| an executor starts (`start()`, or a sub-chain used as a step) | one per execution |
| a loop iteration runs | one per iteration |
| a `choice` branch runs | one per branch execution |
| a `doTry` block runs | one shared by its try, catch and finally parts |

The rules are the same everywhere:

- **Reading** looks in the current scope first, then in the enclosing ones, up to the context passed to `start()`.
- **Writing** always goes to the current scope. Enclosing scopes are never modified.
- **Shadowing**: setting a name that exists in an enclosing scope hides the outer value inside the current scope only.

```java
CommandExecutor.pipelineBuilder()
    .exec(ctx -> ctx.set("color", "red"))
    .choice()
        .when(ctx -> true)
            .exec(ctx -> System.out.println(ctx.get("color", String.class)))  // red: read from outside
            .exec(ctx -> ctx.set("color", "blue"))                            // shadows it in the branch
            .exec(ctx -> System.out.println(ctx.get("color", String.class)))  // blue
        .end()
    .end()
    .exec(ctx -> System.out.println(ctx.get("color", String.class)))          // red again
    .build();
```

### 7.3 Passing data out of a block

Since a block cannot write into the enclosing scope, use a mutable holder created **before** the block, exactly like the [result holder](#62-getting-results-out-of-a-chain):

```java
CommandExecutor.pipelineBuilder()
    .exec(ctx -> ctx.set("squares", new ArrayList<Integer>()))
    .loop(new ForLoop<Integer>("i", () -> 1, i -> i <= 4, i -> i + 1))
        .exec(ctx -> {
            int i = (Integer) ctx.get("i", ForLoop.class).getValue();
            ctx.get("squares", List.class).add(i * i);
        })
    .end()
    .exec(ctx -> System.out.println(ctx.get("squares", List.class)))   // [1, 4, 9, 16]
    .build();
```

For a single value, an `AtomicInteger`, `AtomicReference` or a small class of your own works the same way. A plain collection is fine as long as only the chain's steps use it, since steps run one at a time; use a thread-safe one if wire taps or other threads read it concurrently.

---

## 8. Control Flow: Loops and Branches

### 8.1 Loops

`loop(...)` repeats the enclosed steps while the loop says so. Two loops are provided.

**`ForLoop<T>`**: the classic `for (init; condition; update)`.

```java
CommandExecutor.pipelineBuilder()
    .loop(new ForLoop<Integer>("page", () -> 1, page -> page <= 3, page -> page + 1))
        .exec((ctx, chain) -> {
            int page = (Integer) ctx.get("page", ForLoop.class).getValue();
            catalog.fetchPage(page).whenComplete((items, error) -> {
                if (error != null) {
                    chain.fail(error);
                } else {
                    System.out.println("Page " + page + ": " + items.size() + " items");
                    chain.next();
                }
            });
        })
    .end()
    .build();
```

The pages are fetched **one after the other**: page 2 is requested only after page 1 arrived.

**`TimedLoop`**: repeats its steps until a duration (milliseconds) has elapsed. It checks the time before each iteration, so the iteration in progress always completes.

```java
CommandExecutor.pipelineBuilder()
    .loop(new TimedLoop("polling", 10_000))
        .exec((ctx, chain) -> jobService.status(jobId).whenComplete((status, error) -> {
            if (error != null) {
                chain.fail(error);
            } else {
                System.out.println("Cycle " + ctx.get("polling", TimedLoop.class).getCycle() + ": " + status);
                chain.next();
            }
        }))
        .exec((ctx, chain) -> scheduler.schedule(chain::next, 1, TimeUnit.SECONDS))   // pause between polls
    .end()
    .build();
```

`TimedLoop` exposes `getCycle()` (completed iterations), `getElapsedTime()`, `getStart()` and `getDuration()`.

**How loops behave**

- The **loop variable** (the first constructor argument) is the loop object itself, stored in the scope that contains the loop. Steps read it with `ctx.get("name", ForLoop.class)` (or `TimedLoop.class`) and call its getters. It stays readable after the loop, with its final value. Pass `null` if you do not need it.
- **Each iteration runs in a new scope**: variables set in one iteration are not visible in the next one, nor after the loop. To accumulate results, use a holder created before the loop (see [Passing data out of a block](#73-passing-data-out-of-a-block)).
- If a step of the body fails, the loop stops and the failure propagates.
- Loops nest freely. A loop object keeps the iteration state, so do not run the same instance in two executions at the same time; sequential reuse is fine, since it is re-initialized each time the loop starts.
- An empty body or a body completing immediately is fine, even for many iterations.
- The functions of a `ForLoop` receive only the loop value, not the context: the number of iterations cannot depend on a context variable. When it must (for example, one iteration per element of a list computed by a previous step), write your own loop, as shown below.

**Writing your own loop**

Extend `AbstractLoop` and implement `init()`, `hasNext()` and `next()`. A loop can also override `execute(ctx, chain)` to read what it needs from the context when the chain reaches it. For example, a loop over the elements of a list stored in the context:

```java
public class ForEachLoop extends AbstractLoop {

    private final String listName;
    private List<?> items = List.of();
    private int index;

    /**
     * @param varName  name under which the loop is visible to its steps
     * @param listName name of the context variable holding the list to iterate
     */
    public ForEachLoop(String varName, String listName) {
        super(varName);
        this.listName = listName;
    }

    @Override
    public void execute(Context ctx, CommandChain chain) {
        items = ctx.get(listName, List.class);   // read the list when the loop is reached
        super.execute(ctx, chain);               // then run the loop as usual
    }

    @Override
    protected void init() {      // called each time the loop starts
        index = 0;
    }

    @Override
    public boolean hasNext() {   // checked before each iteration
        return index < items.size();
    }

    @Override
    public void next() {         // called after each iteration
        index++;
    }

    public Object getCurrent() {
        return items.get(index);
    }
}
```

```java
CommandExecutor.pipelineBuilder()
    .exec(ctx -> ctx.set("files", List.of("a.txt", "b.txt", "c.txt")))
    .loop(new ForEachLoop("file", "files"))
        .exec(ctx -> System.out.println("Processing " + ctx.get("file", ForEachLoop.class).getCurrent()))
    .end()
    .build();
```

### 8.2 Choice

`choice()` runs the **first** branch whose condition is true, like an `if / else if / else`:

```java
CommandExecutor.pipelineBuilder()
    .exec(ctx -> ctx.set("amount", 250))
    .choice()
        .when(ctx -> ctx.get("amount", Integer.class) > 1000)
            .exec(ctx -> System.out.println("Requires manager approval"))
        .end()
        .when(ctx -> ctx.get("amount", Integer.class) > 100)
            .exec(ctx -> System.out.println("Requires a second signature"))   // this one runs
        .end()
        .otherwise()
            .exec(ctx -> System.out.println("Approved automatically"))
        .end()
    .end()
    .build();
```

- Conditions are evaluated in order when the choice is reached; the remaining ones are skipped after the first match.
- `otherwise()` is optional and must be the last branch: defining a `when` after it, or two `otherwise`, throws `IllegalStateException` while building. If no branch matches and there is no `otherwise`, the chain simply continues.
- Each branch is closed by its own `end()`, and the choice by a final `end()`.
- Each branch runs in its own scope.
- A condition that throws (for example a `NullPointerException` because a variable is missing) fails the chain.

### 8.3 Single conditional step

For a single step, `Commands.conditional` is lighter than a `choice`:

```java
import static com.jaewa.commandchain.Commands.conditional;

.exec(conditional(ctx -> ctx.get("newsletter", Boolean.class), new SendEmail(mailClient)))
.exec(conditional(ctx -> ctx.get("premium", Boolean.class),
        (ctx, chain) -> { ctx.set("discount", 20); chain.next(); },
        (ctx, chain) -> { ctx.set("discount", 0); chain.next(); }))
```

Unlike a branch, a conditional step does not create a scope: it runs in the scope of the chain.

---

## 9. Error Handling

### 9.1 How a chain fails

A step fails when:

- a `Command` throws (any exception or error);
- an `AsyncCommand` calls `chain.fail(error)`, or throws from `execute`;
- a future wrapped with `Commands.async(future)` completes exceptionally;
- a `withTimeout` step does not complete in time (`CommandTimeoutException`);
- a sub-chain, loop or branch fails.

The failure first goes to the `onFailure` handler of the executor running the step, if any. If it is not handled there, it propagates to the enclosing block, and so on up to the future returned by `start()`, where it completes the future exceptionally. A `doTry` block on the way can catch it.

### 9.2 Default behavior

Without handlers, the first failure stops the execution: the remaining steps are skipped and the future completes exceptionally with the original exception.

```java
CommandExecutor.pipelineBuilder()
    .exec(ctx -> System.out.println("step 1"))
    .exec(ctx -> { throw new IllegalArgumentException("bad input"); })
    .exec(ctx -> System.out.println("step 3"))   // never runs
    .build()
    .start(new DefaultContext())
    .whenComplete((ignored, error) -> System.out.println("Failed with " + error));
// step 1
// Failed with java.lang.IllegalArgumentException: bad input
```

### 9.3 The `onFailure` handler

`onFailure` sets a handler invoked when a step of that executor fails. The handler decides what happens next:

| The handler... | Effect |
|---|---|
| calls `chain.next()` | The error is swallowed and the execution **resumes from the step after the failed one**. |
| calls `chain.fail(error)` | The execution stops with `error` (the original one or a new one). |
| throws | Same as `chain.fail(thrown)`; the original error is attached to it as *suppressed*. |

Two forms exist:

```java
// FailureHandler: runs the code, then resumes (it calls chain.next() for you).
.onFailure(error -> log.warn("Step failed, continuing", error))

// AsyncFailureHandler: you decide, and may do it asynchronously.
.onFailure((error, chain) -> {
    if (error instanceof TimeoutException) {
        chain.next();       // tolerate timeouts
    } else {
        chain.fail(error);  // stop on anything else
    }
})
```

Things to know:

- The handler is **not positional**: wherever you call `onFailure` in the builder, it applies to every step of the executor or block being built. Calling it twice keeps the last handler.
- It is invoked once per failing step: if a later step fails too, it is invoked again.
- It belongs to the executor or block where it is declared. Inside a block (a branch, a loop body, a try part) it handles the failures of that block only:

```java
CommandExecutor.pipelineBuilder()
    .choice()
        .when(ctx -> true)
            .exec(ctx -> { throw new IllegalStateException("optional step failed"); })
            .exec(ctx -> System.out.println("branch continues"))
            .onFailure(error -> System.out.println("handled in the branch: " + error.getMessage()))
        .end()
    .end()
    .exec(ctx -> System.out.println("after the choice"))
    .build();
// handled in the branch: optional step failed
// branch continues
// after the choice
```

### 9.4 try / catch / finally

For structured handling, `doTry()` opens a block with up to three parts:

```java
CommandExecutor.pipelineBuilder()
    .doTry()
        .exec(ctx -> ctx.set("connection", dataSource.getConnection()))
        .exec(ctx -> {
            try (Statement statement = ctx.get("connection", Connection.class).createStatement()) {
                statement.executeUpdate("UPDATE stock SET qty = qty - 1 WHERE item = 'book'");
            }
        })
    .doCatch(SQLTransientException.class)
        .exec(ctx -> System.out.println("Temporary problem, will retry later"))
    .doCatch(SQLException.class)
        .exec(ctx -> {
            Throwable error = ctx.get(TryCatchCommand.CAUGHT_EXCEPTION, Throwable.class);
            System.out.println("Database error: " + error.getMessage());
        })
    .doFinally()
        .exec(ctx -> {
            Connection connection = ctx.get("connection", Connection.class);
            if (connection != null) {
                connection.close();
            }
        })
    .end()
    .build();
```

How it works:

1. The **try** steps run. If they all succeed, the finally part runs and the chain continues.
2. If a try step fails, the **catch** part is chosen by the type of the error: the catch declared for the error's own class wins, otherwise the one for its closest superclass. (Declaration order does not matter, and interfaces are not considered.) The handled error is available in the context as `TryCatchCommand.CAUGHT_EXCEPTION`.
3. The **finally** part runs in every case: after success, after a catch, and when no catch matched.
4. After the finally part:
   - if no catch matched, the original error propagates;
   - if a catch or the finally part failed, that failure propagates (a failure in finally takes precedence);
   - otherwise the chain continues normally: the caught error is considered handled.

The try, catch and finally parts **share one scope**, so a variable set in the try part (like the connection above) is visible in the catch and finally parts. Like any other block, that scope disappears at `end()`.

`doCatch` and `doFinally` are optional (a try with only a finally is a valid "cleanup" block). Declaring the same catch type twice, or two finally parts, throws `IllegalArgumentException`.

### 9.5 Which one to use

- Use **`onFailure`** to tolerate or log failures of individual steps and keep going, or to translate errors.
- Use **`doTry`** when some steps form a unit that needs cleanup, or when different error types need different recovery steps.
- Use **neither** when any failure should simply stop the algorithm: that is the default.

---

## 10. Timeouts and Interruption

### 10.1 Timeouts

An asynchronous step that never calls `next()` or `fail()` would block the chain forever. `Commands.withTimeout` guards it:

```java
import static com.jaewa.commandchain.Commands.withTimeout;

.exec(withTimeout(5, TimeUnit.SECONDS, (ctx, chain) ->
        paymentGateway.charge(ctx.get("amount", Integer.class)).whenComplete((receipt, error) -> {
            if (error != null) {
                chain.fail(error);
            } else {
                ctx.set("receipt", receipt);
                chain.next();
            }
        })))
```

If the step completes within the timeout, nothing changes. Otherwise the step fails with a `CommandTimeoutException` (which you can tolerate in `onFailure` or catch with `doCatch`).

The timeout does not stop the work the step started: the payment above may still complete later. Its late `next()` or `fail()` is simply ignored. Use the gateway's own cancellation mechanism, if it has one, when that matters.

`withTimeout` also accepts a synchronous `Command`, but it cannot interrupt a blocking call: the step fails after the timeout, while the thread stays busy until the call returns.

### 10.2 Interruption

To stop a running chain, call `executor.interrupt()`. A step can also stop the chain it belongs to with `ctx.interrupt()`.

```java
CommandExecutor executor = CommandExecutor.pipelineBuilder()
    .loop(new TimedLoop("download", 60_000))
        .exec((ctx, chain) -> downloader.nextChunk().whenComplete((chunk, error) -> {
            if (error != null) {
                chain.fail(error);
            } else {
                if (chunk.isLast()) {
                    ctx.interrupt();     // nothing left to do: stop the whole chain
                }
                chain.next();
            }
        }))
    .end()
    .build();

CompletableFuture<Void> done = executor.start(new DefaultContext());
cancelButton.addActionListener(e -> executor.interrupt());   // or stop it from the outside
```

How interruption works:

- The step in progress is **not** stopped: interruption is checked **before each step**. When the step in progress calls `next()`, the execution stops instead of running the next step.
- The future returned by `start()` completes exceptionally with a `CommandInterruptedException`.
- The interruption applies to the whole running chain, including the blocks it is inside (loops, branches, sub-chains, try blocks). Remaining steps do not run, and that includes `doCatch` and `doFinally` parts: an interruption cannot be caught, and cleanup that must always happen belongs outside the chain (for example in a `whenComplete` on the future returned by `start()`).
- The executor where the interruption is detected does not invoke its `onFailure` handler. When it is detected inside a block, the enclosing executors see the block fail with `CommandInterruptedException`, so their handlers are invoked, but they cannot resume the chain: it is still interrupted.
- The context you passed to `start()` is **not** marked as interrupted, so you can reuse it. Conversely, if you interrupt that context yourself, every chain running with it stops.

```java
DefaultContext session = new DefaultContext();
executor.start(session);
// ...
session.interrupt();   // stops every chain started with this context
```

---

## 11. Dynamic Commands and Continuous Mode

### 11.1 Adding commands while running

A step can append commands with `chain.add(...)`. The new command is appended **at the end** of the executor, not after the current step:

```java
CommandExecutor.queueBuilder()
    .exec((ctx, chain) -> {
        for (String file : List.of("a.csv", "b.csv")) {
            chain.add((c, ch) -> {
                System.out.println("Importing " + file);
                ch.next();
            });
        }
        chain.next();
    })
    .exec(ctx -> System.out.println("Scheduled the imports"))
    .build();
// Scheduled the imports
// Importing a.csv
// Importing b.csv
```

Use a **queue** executor (`queueBuilder()`) for dynamic commands. In a pipeline, added commands become part of the pipeline: they also run in every later execution, and if the same step adds them again they accumulate.

`chain.add(...)` only works while the step is active (before it calls `next()` or `fail()`).

### 11.2 Continuous mode: a background worker

`startContinuous(ctx)` turns an executor into a worker that keeps accepting commands. Commands added with `executor.add(...)` while the worker is idle start running right away:

```java
CommandExecutor worker = CommandExecutor.queueBuilder().build();
Future<Void> status = worker.startContinuous(new DefaultContext());

// Elsewhere in the application, whenever there is work to do:
worker.add((ctx, chain) -> {
    System.out.println("Sending notification");
    chain.next();
});
worker.add(Commands.async((Command) ctx -> System.out.println("Cleaning temporary files")));
```

- Commands run one at a time, in the order they were added.
- `status.isDone()` is `true` when all commands added so far have run (or the execution failed or was interrupted). Adding a command resumes the work and makes `status` not done again; `status.get()` waits for the commands queued so far.
- With a queue source each command runs once and is discarded.
- An unhandled failure completes `status` exceptionally. Set an `onFailure` handler that calls `chain.next()` if a failing job must not affect the following ones.

---

## 12. Command Decorators Reference

The `Commands` class contains static methods that build or wrap commands. Import them statically for readability: `import static com.jaewa.commandchain.Commands.*;`

| Method | Description |
|---|---|
| `async(Command)` | Adapts a synchronous command: `next()` on return, `fail(e)` on throw. |
| `async(Runnable)` | Same, for a `Runnable`. |
| `async(CompletableFuture<?>)` | `next()` when the future completes, `fail(e)` when it fails. The future is created at build time (see [4.2](#42-steps-backed-by-a-completablefuture)). |
| `async(FailureHandler)` | Adapts a synchronous failure handler: runs it, then `next()`. |
| `wireTap(Runnable)` | Runs the runnable on another thread and moves on immediately. |
| `wireTap(Function<Context,T>, Consumer<T>)` | Extracts a value now, consumes it on another thread, moves on immediately. |
| `conditional(Predicate<Context>, AsyncCommand)` | Runs the command only if the predicate holds; otherwise moves on. |
| `conditional(Predicate<Context>, AsyncCommand, AsyncCommand)` | Runs the first or the second command depending on the predicate. |
| `withTimeout(long, TimeUnit, AsyncCommand)` / `(…, Command)` | Fails with `CommandTimeoutException` if the command does not complete in time. |
| `logged(String, AsyncCommand)` / `(String, Command)` | Logs at `INFO` when the command starts and when it completes or fails. |
| `logged(String, Level, AsyncCommand)` / `(String, Level, Command)` | Same, at the given SLF4J level. |
| `onEventQueue(AsyncCommand)` / `(Command)` | Runs the command on the Swing/AWT Event Dispatch Thread. |
| `onEventQueue(AsyncFailureHandler)` / `(FailureHandler)` | Runs the failure handler on the Event Dispatch Thread. |

Decorators compose:

```java
import static com.jaewa.commandchain.Commands.*;

.exec(logged("ChargeCard", withTimeout(10, TimeUnit.SECONDS, new ChargeCard(gateway))))
```

---

## 13. Threads, Executors and Swing

### 13.1 The default thread pool

Steps run on a shared, unbounded cached thread pool of **daemon** threads named `command-chain-N`. Being daemon threads, they never keep the JVM alive: if `main` returns without waiting for a chain, the JVM may exit before the chain completes. Wait on the future returned by `start()` when that matters.

Since steps are expected to be short or asynchronous, few threads are normally in use at the same time, whatever the number of running chains: a step waiting for a callback does not occupy a thread.

### 13.2 Using your own executor

`ExecutorService.setExecutorSupplier` replaces the pool for all chains (the class is `com.jaewa.commandchain.service.ExecutorService`, not the JDK interface):

```java
import com.jaewa.commandchain.service.ExecutorService;
import java.util.concurrent.Executors;

// A bounded pool
ExecutorService.setExecutorSupplier(() -> Executors.newFixedThreadPool(4));

// Virtual threads (Java 21+)
ExecutorService.setExecutorSupplier(Executors::newVirtualThreadPerTaskExecutor);
```

Call it at application startup. When the default pool is replaced, it is shut down gracefully (tasks already submitted still run). An executor provided by your supplier is never shut down by the library: its lifecycle is yours.

### 13.3 Swing and the Event Dispatch Thread

Swing components must be accessed on the Event Dispatch Thread. Wrap the steps that touch the UI with `onEventQueue`:

```java
import static com.jaewa.commandchain.Commands.onEventQueue;

CommandExecutor.pipelineBuilder()
    .exec(onEventQueue((Command) ctx -> statusLabel.setText("Loading...")))
    .exec((ctx, chain) -> loadData().whenComplete((data, error) -> {
        if (error != null) {
            chain.fail(error);
        } else {
            ctx.set("data", data);
            chain.next();
        }
    }))
    .exec(onEventQueue((Command) ctx -> table.setModel(new DataModel(ctx.get("data", List.class)))))
    .onFailure(onEventQueue((FailureHandler) error -> statusLabel.setText("Error: " + error.getMessage())))
    .build()
    .start(new DefaultContext());
```

---

## 14. Logging

The library logs through SLF4J:

| Level | Message |
|---|---|
| `DEBUG` | Each command executed by an executor (using the command's `toString()`). |
| `INFO` (configurable) | Start, completion and failure of commands wrapped with `logged(...)`. |
| `WARN` | An execution stopped because of an interruption. |
| `ERROR` | A command called `next()`/`fail()` twice, or used its chain after it was no longer active. These usually reveal a bug in the command. |

To make a chain easy to follow in the logs, wrap the important steps with `logged`, or give your command classes a meaningful `toString()`:

```java
import static com.jaewa.commandchain.Commands.logged;

CommandExecutor.pipelineBuilder()
    .exec(logged("LoadCustomer", new LoadCustomer(customers)))
    .exec(logged("ComputeInvoice", ctx -> ctx.set("invoice", invoicing.compute(ctx))))
    .build();
// INFO  Executing command: LoadCustomer
// INFO  Completed command: LoadCustomer
// INFO  Executing command: ComputeInvoice
// INFO  Completed command: ComputeInvoice
```

---

## 15. Using the API Without the Builder

The builder is a convenience over a small object model that can also be used directly, for example to assemble chains from configuration.

`add(...)` on executors and blocks accepts only `AsyncCommand`: use a two-parameter lambda that calls `chain.next()`, or wrap a `Command` with `Commands.async((Command) ...)`.

```java
CommandExecutor executor = new CommandExecutor(new CommandPipeline());   // or new CommandQueue()

executor.add((ctx, chain) -> {
    System.out.println("Step 1");
    chain.next();
});

ForLoop<Integer> loop = new ForLoop<>("i", () -> 0, i -> i < 3, i -> i + 1);
loop.add(Commands.async((Command) ctx -> System.out.println("Iteration " + ctx.get("i", ForLoop.class).getValue())));
executor.add(loop);

ChoiceCommand choice = new ChoiceCommand();
choice.when(ctx -> ctx.get("verbose", Boolean.class) != null);
choice.add(Commands.async((Command) ctx -> System.out.println("Verbose mode")));
choice.otherwise();
choice.add(Commands.async((Command) ctx -> System.out.println("Quiet mode")));
executor.add(choice);

TryCatchCommand tryCatch = new TryCatchCommand();
tryCatch.add((ctx, chain) -> { throw new IllegalStateException("boom"); });
tryCatch.doCatch(IllegalStateException.class);
tryCatch.add(Commands.async((Command) ctx -> System.out.println("Caught: "
        + ctx.get(TryCatchCommand.CAUGHT_EXCEPTION, Throwable.class).getMessage())));
executor.add(tryCatch);

// Equivalent of the builder's onFailure(...)
executor.setFailureHandler(Commands.async((FailureHandler) error -> System.err.println("Step failed: " + error)));

executor.start(new DefaultContext()).get(5, TimeUnit.SECONDS);
```

On blocks, `add(...)` appends to the part being defined: the branch of the last `when`/`otherwise`, or the try, catch or finally part of the last `doCatch`/`doFinally`.

---

## 16. A Complete Example

A runnable program that puts the pieces together. An order is processed by:

1. validating it;
2. reserving each item, one at a time, with a simulated asynchronous warehouse service guarded by a timeout;
3. charging the customer;
4. always releasing the warehouse lock, whatever happened;
5. sending a notification as a side effect.

A result object, created by the caller, collects what happened.

```java
import static com.jaewa.commandchain.Commands.logged;
import static com.jaewa.commandchain.Commands.withTimeout;

import com.jaewa.commandchain.AbstractLoop;
import com.jaewa.commandchain.AsyncCommand;
import com.jaewa.commandchain.CommandChain;
import com.jaewa.commandchain.CommandExecutor;
import com.jaewa.commandchain.CommandTimeoutException;
import com.jaewa.commandchain.Context;
import com.jaewa.commandchain.DefaultContext;
import com.jaewa.commandchain.TryCatchCommand;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public class OrderProcessing {

    static class Order {
        final String id;
        final List<String> items;
        final int total;

        Order(String id, List<String> items, int total) {
            this.id = id;
            this.items = items;
            this.total = total;
        }
    }

    /** Collects the outcome: created by the caller, filled by the chain. */
    static class Outcome {
        final List<String> log = new ArrayList<>();
        String status = "unknown";
    }

    static class OutOfStockException extends Exception {
        OutOfStockException(String item) {
            super(item + " is out of stock");
        }
    }

    /** The loop of section 8.1: one iteration per element of a list in the context. */
    static class ForEachLoop extends AbstractLoop {
        private final String listName;
        private List<?> items = List.of();
        private int index;

        ForEachLoop(String varName, String listName) {
            super(varName);
            this.listName = listName;
        }

        @Override
        public void execute(Context ctx, CommandChain chain) {
            items = ctx.get(listName, List.class);
            super.execute(ctx, chain);
        }

        @Override
        protected void init() {
            index = 0;
        }

        @Override
        public boolean hasNext() {
            return index < items.size();
        }

        @Override
        public void next() {
            index++;
        }

        Object getCurrent() {
            return items.get(index);
        }
    }

    /** A fake warehouse answering asynchronously after 100 ms. */
    static CompletableFuture<Void> reserve(String item) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS).execute(() -> {
            if (item.equals("unicorn")) {
                result.completeExceptionally(new OutOfStockException(item));
            } else {
                result.complete(null);
            }
        });
        return result;
    }

    /** Reserves the current item of the "item" loop. */
    static AsyncCommand reserveCurrentItem() {
        return (ctx, chain) -> {
            String item = (String) ctx.get("item", ForEachLoop.class).getCurrent();
            reserve(item).whenComplete((ignored, error) -> {
                if (error != null) {
                    chain.fail(error);
                } else {
                    ctx.get("outcome", Outcome.class).log.add("reserved " + item);
                    chain.next();
                }
            });
        };
    }

    static CommandExecutor buildProcess() {
        return CommandExecutor.pipelineBuilder()
            .exec(logged("Validate", ctx -> {
                Order order = ctx.get("order", Order.class);
                if (order.items.isEmpty()) {
                    throw new IllegalArgumentException("Order " + order.id + " has no items");
                }
                ctx.set("items", order.items);
            }))
            .doTry()
                .exec(ctx -> ctx.get("outcome", Outcome.class).log.add("lock acquired"))
                .loop(new ForEachLoop("item", "items"))
                    .exec(withTimeout(2, TimeUnit.SECONDS, reserveCurrentItem()))
                .end()
                .exec(logged("Charge", ctx -> ctx.get("outcome", Outcome.class)
                        .log.add("charged " + ctx.get("order", Order.class).total + " EUR")))
                .exec(ctx -> ctx.get("outcome", Outcome.class).status = "completed")
            .doCatch(OutOfStockException.class)
                .exec(ctx -> ctx.get("outcome", Outcome.class).status = "rejected: "
                        + ctx.get(TryCatchCommand.CAUGHT_EXCEPTION, Throwable.class).getMessage())
            .doCatch(CommandTimeoutException.class)
                .exec(ctx -> ctx.get("outcome", Outcome.class).status = "warehouse not responding")
            .doFinally()
                .exec(ctx -> ctx.get("outcome", Outcome.class).log.add("lock released"))
            .end()
            .wireTap(ctx -> ctx.get("outcome", Outcome.class).status,
                    status -> System.out.println("[notification] order status: " + status))
            .build();
    }

    static void process(CommandExecutor process, Order order) throws Exception {
        Outcome outcome = new Outcome();
        DefaultContext ctx = new DefaultContext();
        ctx.set("order", order);
        ctx.set("outcome", outcome);

        process.start(ctx).get(10, TimeUnit.SECONDS);
        System.out.println(order.id + " -> " + outcome.status + " " + outcome.log);
    }

    public static void main(String[] args) throws Exception {
        CommandExecutor process = buildProcess();   // built once, run for each order
        process(process, new Order("A-1", List.of("book", "pen", "lamp"), 42));
        process(process, new Order("A-2", List.of("book", "unicorn", "lamp"), 99));
        Thread.sleep(100);                          // let the last notification print
    }
}
```

Output (without the `INFO` lines of the `logged` steps; the notification lines run in parallel, so they may appear in a slightly different position):

```
A-1 -> completed [lock acquired, reserved book, reserved pen, reserved lamp, charged 42 EUR, lock released]
[notification] order status: completed
A-2 -> rejected: unicorn is out of stock [lock acquired, reserved book, lock released]
[notification] order status: rejected: unicorn is out of stock
```

Things to notice:

- The process is **built once** and run for each order: each run has its own scope, and the caller's context is never modified.
- The `Outcome` object is the [result holder](#62-getting-results-out-of-a-chain): the loop body and the catch parts update it, although they run in their own scopes. The `items` list, instead, is set by the first step in the chain's scope, where the loop can read it.
- The reservations happen **sequentially and without blocking threads**: each one waits 100 ms for the warehouse.
- For order `A-2` the loop stops at the failing item, the `OutOfStockException` is caught by its own `doCatch`, and the `doFinally` part releases the lock. The error has been handled, so the chain then **continues normally** and the notification is still sent.

---

## 17. Pitfalls and Best Practices

- **Always call `next()` or `fail()`**, on every path of an asynchronous step, including error paths. Guard steps that depend on external systems with `withTimeout`.
- **Do not block inside steps** (`Thread.sleep`, `future.get()`, blocking I/O when an asynchronous API exists): call `next()` from a callback instead. Blocking works, but occupies a pool thread for nothing.
- **Do not expect variables to leak out of blocks.** Loops, branches, try blocks and sub-chains have their own scope; use a holder object to pass data out.
- **Read results from a holder or from `getCurrentContext()`**, not from the context passed to `start()`.
- **Use `whenComplete`/`handle` on the original future** when bridging `CompletableFuture`s, so that `doCatch` matches the real exception type.
- **Prefer a queue executor for dynamic commands**: in a pipeline, added commands stay for good.
- **Remember that `Commands.async(future)` is eager**: the future already exists when the chain is built.
- **One execution at a time per executor**: to run the same algorithm concurrently, build one executor per concurrent execution (building is cheap). The same applies to loop objects.
- **`onFailure(error -> ...)` resumes the chain** after logging. Use the two-argument form and call `chain.fail(error)` when the failure must stop the execution.
- **Wait for the future in `main`**: the library's threads are daemon threads.

---

## 18. License

Released under the [Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0.txt).

---

Developed with ❤️ by Jaewa.
