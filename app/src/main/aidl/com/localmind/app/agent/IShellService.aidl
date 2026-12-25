package com.localmind.app.agent;

/** Runs in a process of its own that Shizuku starts with the rights of ADB. */
interface IShellService {
    /** The number is the one that Shizuku calls to end the service. */
    void destroy() = 16777114;
    /** The first line is the exit code; the output follows. */
    String run(String command, int timeoutSeconds) = 1;
}
