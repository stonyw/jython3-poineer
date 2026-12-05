package org.python.core;

import java.math.BigInteger;

/**
 * {@code _signal}: the C half of the {@code signal} module, as much of it as the standard library
 * this runtime runs asks for.
 *
 * <p>There is no signal delivery to imitate: a Python program here cannot receive {@code SIGINT}
 * from the operating system, because the interpreter is a JVM process and the handlers would be
 * JVM-wide rather than per-runtime. So what is kept is the bookkeeping the reference keeps in
 * Python-visible state — which handler a signal number was last given — and the constants and the
 * one callable {@code signal.py} and {@code unittest.signals} read at module scope.
 *
 * <p>{@code SIGKILL} is here for {@code subprocess.Popen.kill}, which names it before it asks whether
 * there is still a process to signal; the standard library's own test harness calls that in a
 * {@code finally} on every child it starts.
 *
 * <p>The handler table lives in this module's builder rather than in a static field, so two runtimes
 * in one JVM do not see each other's handlers. {@code SIGINT} starts out holding
 * {@link #defaultIntHandler}, which is what the reference's initialization installs: reading
 * {@code signal.getsignal(signal.SIGINT)} before anything is set answers that function rather than
 * {@code SIG_DFL}, and {@code unittest.signals} relies on being able to call it.
 */
final class SignalModule {

    /** The two handler sentinels, whose numbers the reference fixes at 0 and 1. */
    private static final int SIG_DFL = 0;
    private static final int SIG_IGN = 1;

    /** The one signal {@code signal.py} has to be able to name for {@code unittest} to import. */
    private static final int SIGINT = 2;

    /** The POSIX number; {@code subprocess.kill} names it, and it is only read, never delivered. */
    private static final int SIGKILL = 9;

    /** macOS's {@code NSIG}: the size of the signal table, one past the highest valid number. */
    private static final int NSIG = 32;

    /**
     * The handler installed for each signal number, and the wakeup descriptor, for the runtime that
     * built this module. Signals never arrive from the operating system, but a program can still ask
     * the interpreter to raise one for itself ({@code os.kill(os.getpid(), sig)},
     * {@code signal.raise_signal}), and that call runs the handler recorded here.
     */
    private static PyDict handlers;
    private static int wakeupFd = -1;

    /**
     * macOS's signal numbers, one per name.
     *
     * <p>{@code signal.py} builds {@code signal.Signals} out of every upper-case name this module
     * defines, so the whole table has to be present and not just the numbers the runtime itself
     * names. They are read, never delivered.
     */
    private static final Object[][] SIGNALS = {
        {"SIGHUP", 1}, {"SIGINT", 2}, {"SIGQUIT", 3}, {"SIGILL", 4},
        {"SIGTRAP", 5}, {"SIGABRT", 6}, {"SIGEMT", 7}, {"SIGFPE", 8},
        {"SIGKILL", 9}, {"SIGBUS", 10}, {"SIGSEGV", 11}, {"SIGSYS", 12},
        {"SIGPIPE", 13}, {"SIGALRM", 14}, {"SIGTERM", 15}, {"SIGURG", 16},
        {"SIGSTOP", 17}, {"SIGTSTP", 18}, {"SIGCONT", 19}, {"SIGCHLD", 20},
        {"SIGTTIN", 21}, {"SIGTTOU", 22}, {"SIGIO", 23}, {"SIGXCPU", 24},
        {"SIGXFSZ", 25}, {"SIGVTALRM", 26}, {"SIGPROF", 27}, {"SIGWINCH", 28},
        {"SIGINFO", 29}, {"SIGUSR1", 30}, {"SIGUSR2", 31},
    };

    /** macOS's {@code strsignal(3)} descriptions, one per signal number. */
    private static final String[] DESCRIPTIONS = {
        null,
        "Hangup", "Interrupt", "Quit", "Illegal instruction",
        "Trace/BPT trap", "Abort trap", "EMT trap", "Floating point exception",
        "Killed", "Bus error", "Segmentation fault", "Bad system call",
        "Broken pipe", "Alarm clock", "Terminated", "Urgent I/O condition",
        "Suspended (signal)", "Suspended", "Continued", "Child exited",
        "Stopped (tty input)", "Stopped (tty output)", "I/O possible",
        "Cputime limit exceeded", "Filesize limit exceeded", "Virtual timer expired",
        "Profiling timer expired", "Window size changes", "Information request",
        "User defined signal 1", "User defined signal 2",
    };

    private SignalModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("_signal");
        PyRuntime.markBuiltIn(module, "_signal");

        module.set("SIG_DFL", PyInt.of(SIG_DFL));
        module.set("SIG_IGN", PyInt.of(SIG_IGN));
        module.set("SIGINT", PyInt.of(SIGINT));
        module.set("SIGKILL", PyInt.of(SIGKILL));
        for (Object[] signal : SIGNALS) {
            module.set((String) signal[0], PyInt.of((Integer) signal[1]));
        }
        // NSIG is the number of entries in the platform's signal table, and the reference's own value
        // here is macOS's 32. A signal number past it is out of range in the reference too; this
        // runtime does not deliver signals, so the number is only ever read.
        module.set("NSIG", PyInt.of(NSIG));
        // `signal.valid_signals` wraps each of these numbers in the `Signals` enum, so the answer is
        // the whole table the platform has, which here is 1 through NSIG-1.
        module.set("valid_signals", PyNativeFunction.positional("valid_signals", args -> {
            Arguments.none("valid_signals", args, null);
            PyObject[] numbers = new PyObject[NSIG - 1];
            for (int n = 1; n < NSIG; n++) {
                numbers[n - 1] = PyInt.of(n);
            }
            return PySet.of(numbers);
        }));

        // One table for this module: keyed by signal number, holding the handler last installed.
        handlers = PyDict.empty();
        PyObject defaultIntHandler =
                new PyNativeFunction("default_int_handler", SignalModule::defaultIntHandler);
        module.set("default_int_handler", defaultIntHandler);
        handlers.put(PyInt.of(SIGINT), defaultIntHandler);

        module.set("getsignal", PyNativeFunction.positional("getsignal", args -> {
            Arguments.exactly("getsignal", args, null, 1);
            int number = signalNumber("getsignal", args[0]);
            PyObject handler = handlers.get(PyInt.of(number));
            return handler == null ? PyInt.of(SIG_DFL) : handler;
        }));
        module.set("signal", PyNativeFunction.positional("signal", args -> {
            Arguments.exactly("signal", args, null, 2);
            int number = signalNumber("signal", args[0]);
            PyObject handler = checkedHandler(args[1]);
            PyObject previous = handlers.get(PyInt.of(number));
            handlers.put(PyInt.of(number), handler);
            return previous == null ? PyInt.of(SIG_DFL) : previous;
        }));
        // The descriptor a signal handler writes a byte to. A handler this runtime raises through
        // `raise_signal` writes the signal number there, which is the observable part of the reference's
        // wakeup protocol; nothing arrives from the operating system to write on its own.
        wakeupFd = -1;
        module.set("set_wakeup_fd", new PyNativeFunction("set_wakeup_fd", (args, kwNames) -> {
                    int positional = Arguments.positional(args, kwNames);
                    if (positional == 2) {
                        throw Slots.typeError(
                                "set_wakeup_fd() takes exactly 1 positional argument (2 given)");
                    }
                    if (positional != 1) {
                        throw Slots.typeError(
                                "set_wakeup_fd() takes exactly 1 positional argument (%d given)",
                                positional);
                    }
                    if (kwNames != null) {
                        for (String keyword : kwNames) {
                            if (!keyword.equals("warn_on_full_buffer")) {
                                throw Slots.typeError(
                                        "set_wakeup_fd() got an unexpected keyword argument '%s'",
                                        keyword);
                            }
                        }
                    }
                    BigInteger fd = Numbers.asIndex(args[0]);
                    if (fd.bitLength() > 31 || fd.intValue() < -1) {
                        throw Slots.valueError("invalid fd");
                    }
                    int number = fd.intValue();
                    if (number != -1) {
                        if (!Fds.isOpen(number) && !SocketModule.isSocket(number)) {
                            throw PyRaise.of(PyOSError.create(
                                    ExceptionTypes.OS_ERROR,
                                    new PyObject[] {PyInt.of(9), PyStr.of("Bad file descriptor")}));
                        }
                        if (!SocketModule.isSocket(number) && Fds.blocking(number)) {
                            throw Slots.valueError(
                                    "the fd %d must be in non-blocking mode", number);
                        }
                    }
                    int previous = wakeupFd;
                    wakeupFd = number;
                    return PyInt.of(previous);
                }));
        module.set("raise_signal", PyNativeFunction.positional("raise_signal", args -> {
            Arguments.exactlyOne("raise_signal", args, null);
            return raiseSignal(signalNumber("raise_signal", args[0]));
        }));
        module.set("strsignal", PyNativeFunction.positional("strsignal", args -> {
            Arguments.exactlyOne("strsignal", args, null);
            int number = signalNumber("strsignal", args[0]);
            return PyStr.of(DESCRIPTIONS[number] + ": " + number);
        }));
        return module;
    }

    /**
     * Raise {@code number} in the calling thread, running the handler the program installed.
     *
     * <p>This is the shared half of {@code signal.raise_signal} and {@code os.kill(os.getpid(), sig)}.
     * The operating system never delivered the signal in either case; running the recorded handler
     * here is the observable part of the reference's protocol (the reference queues the number and
     * services it at the next eval checkpoint, so a handler that raises is seen by the very next
     * bytecode either way).
     */
    static PyObject raiseSignal(int number) {
        PyObject handler = handlers == null ? null : handlers.get(PyInt.of(number));
        if (handler == null) {
            handler = PyInt.of(SIG_DFL);
        }
        if (handler instanceof PyInt sentinel && sentinel.getValue().intValue() == SIG_IGN) {
            return PyNone.INSTANCE;
        }
        if (Slots.isCallable(handler)) {
            Slots.call(handler, new PyObject[] {PyInt.of(number), PyNone.INSTANCE}, null);
        } else if (number == SIGINT) {
            throw PyRaise.raise(ExceptionTypes.KEYBOARD_INTERRUPT);
        } else {
            throw PyRaise.of(PyOSError.create(
                    ExceptionTypes.OS_ERROR,
                    new PyObject[] {
                        PyInt.of(22), PyStr.of("Invalid argument"), PyNone.INSTANCE
                    }));
        }
        if (wakeupFd != -1) {
            writeWakeup(wakeupFd, number);
        }
        return PyNone.INSTANCE;
    }

    /** Write the delivered number to the wakeup descriptor; a broken descriptor is ignored. */
    private static void writeWakeup(int fd, int number) {
        try {
            Fds.write(fd, new byte[] {(byte) number});
        } catch (PyRaise ignored) {
            // The reference reports a write error on stderr and carries on; a closed wakeup fd is the
            // caller's business, not a reason to fail the raise.
        }
    }

    /**
     * {@code default_int_handler(signum, frame)}: what {@code SIGINT} does unless a program replaces
     * it, which is to raise {@code KeyboardInterrupt} with no message.
     */
    private static PyObject defaultIntHandler(PyObject[] args, String[] kwNames) {
        Arguments.exactly("default_int_handler", args, null, 2);
        throw PyRaise.raise(ExceptionTypes.KEYBOARD_INTERRUPT);
    }

    /**
     * The signal number, checked the way the reference's clinic converter checks it: an index whose
     * magnitude has to fit a C {@code int}, and a value that is a real signal rather than signal 0.
     */
    private static int signalNumber(String name, PyObject value) {
        BigInteger number = Numbers.asIndex(value);
        if (number.bitLength() > 31) {
            throw Slots.overflowError("Python int too large to convert to C int");
        }
        int signum = number.intValue();
        if (signum < 1 || signum >= NSIG) {
            throw Slots.valueError("signal number out of range");
        }
        return signum;
    }

    /**
     * The handler a write is allowed to store: the two sentinels or anything callable. The reference
     * no longer accepts {@code None} as shorthand for {@code SIG_DFL}; that spelling raises.
     */
    private static PyObject checkedHandler(PyObject handler) {
        if (Slots.isCallable(handler)) {
            return handler;
        }
        if (Numbers.isIndex(handler)) {
            BigInteger number = Numbers.asIndex(handler);
            if (number.equals(BigInteger.valueOf(SIG_DFL))
                    || number.equals(BigInteger.valueOf(SIG_IGN))) {
                return handler;
            }
        }
        throw Slots.typeError(
                "signal handler must be signal.SIG_IGN, signal.SIG_DFL, or a callable object");
    }
}
