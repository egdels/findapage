// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import java.io.File
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG

/**
 * Takes from the PDF process what it does not need, for good. The kernel
 * does it, no program has to be there for it.
 *
 * - seccomp, for all threads: no network, no other program, no file opened
 *   for writing, none changed or deleted.
 * - Landlock, for the calling thread and those it starts: no file is read
 *   outside of Java, this app and the system's own folders. PDFium runs in
 *   this thread only.
 */
internal object LinuxSandbox {
    class Result(val calls: Boolean, val files: Boolean)

    private val linker = Linker.nativeLinker()
    private val arm = System.getProperty("os.arch") in listOf("aarch64", "arm64")

    /** long syscall(long number, ...): always with six arguments, the kernel takes those it knows. */
    private val syscall = linker.downcallHandle(
        linker.defaultLookup().find("syscall").orElseThrow(),
        FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG),
        Linker.Option.firstVariadicArg(1),
    )
    private val open = linker.downcallHandle(
        linker.defaultLookup().find("open").orElseThrow(), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT), Linker.Option.firstVariadicArg(2),
    )

    private fun call(number: Int, vararg arguments: Long): Long {
        val all = LongArray(6) { arguments.getOrElse(it) { 0 } }
        return syscall.invokeWithArguments(number.toLong(), all[0], all[1], all[2], all[3], all[4], all[5]) as Long
    }

    /** [readable] are the folders and files of Java and the app. */
    fun enter(readable: List<String>): Result = Arena.ofConfined().use { arena ->
        // Without it neither is allowed to a common user.
        if (call(if (arm) 167 else 157, NO_NEW_PRIVILEGES, 1) != 0L) return Result(calls = false, files = false)
        val files = files(arena, readable + SYSTEM)
        Result(calls(arena), files)
    }

    private fun files(arena: Arena, readable: List<String>): Boolean {
        // landlock_create_ruleset(NULL, 0, LANDLOCK_CREATE_RULESET_VERSION)
        if (call(444, 0, 0, 1) < 1) return false
        // All that the first version knows: run, write, read, list, remove, make.
        val rules = arena.allocate(8, 8)
        rules.set(JAVA_LONG, 0, 0x1FFF)
        val set = call(444, rules.address(), 8, 0)
        if (set < 0) return false
        for (path in readable) {
            val file = open.invokeWithArguments(arena.allocateFrom(path), O_PATH or O_CLOEXEC) as Int
            if (file < 0) continue
            // struct landlock_path_beneath_attr, packed: long what, int file. Listing is for folders only.
            val rule = arena.allocate(16, 8)
            rule.set(JAVA_LONG, 0, if (File(path).isDirectory) READ or LIST else READ)
            rule.set(JAVA_INT, 8, file)
            call(445, set, 1, rule.address(), 0)
            call(if (arm) 57 else 3, file.toLong())
        }
        return call(446, set, 0) == 0L
    }

    private fun calls(arena: Arena): Boolean {
        val code = filter(arm)
        // struct sock_filter: short code, byte then, byte else, int value
        val program = arena.allocate(8L * code.size, 8)
        code.forEachIndexed { i, step -> program.set(JAVA_LONG, 8L * i, step) }
        // struct sock_fprog: short count, pointer
        val described = arena.allocate(16, 8)
        described.set(java.lang.foreign.ValueLayout.JAVA_SHORT, 0, code.size.toShort())
        described.set(ADDRESS, 8, MemorySegment.ofAddress(program.address()))
        // seccomp(SECCOMP_SET_MODE_FILTER, SECCOMP_FILTER_FLAG_TSYNC, program)
        return call(if (arm) 277 else 317, 1, 1, described.address()) == 0L
    }

    /** The steps the kernel goes through at every call. */
    private fun filter(arm: Boolean): List<Long> {
        fun step(code: Int, then: Int, other: Int, value: Long) = code.toLong() or (then.toLong() shl 16) or (other.toLong() shl 24) or ((value and 0xFFFFFFFFL) shl 32)
        fun load(at: Int) = step(0x20, 0, 0, at.toLong())
        fun give(what: Long) = step(0x06, 0, 0, what)
        fun equal(value: Long, then: Int, other: Int) = step(0x15, then, other, value)
        fun anyOf(bits: Long, then: Int, other: Int) = step(0x45, then, other, bits)
        val steps = mutableListOf<Long>()
        // Numbers of another architecture mean other calls.
        steps += load(4)
        steps += equal(if (arm) 0xC00000B7 else 0xC000003E, 1, 0)
        steps += give(NO)
        steps += load(0)
        if (!arm) {
            // The x32 calls, under numbers of their own.
            steps += step(0x35, 0, 1, 0x40000000)
            steps += give(NO)
        }
        // "Unknown" makes the C library take the older call, whose arguments can be looked at.
        for (number in listOf(435, 437)) {
            steps += equal(number.toLong(), 0, 1)
            steps += give(UNKNOWN)
        }
        for (number in if (arm) NEVER_ARM else NEVER_X64) {
            steps += equal(number.toLong(), 0, 1)
            steps += give(NO)
        }
        // clone: threads, but no process.
        steps += equal(if (arm) 220 else 56, 0, 4)
        steps += load(16)
        steps += anyOf(0x00010000, 1, 0)
        steps += give(NO)
        steps += give(YES)
        // openat: for reading only.
        steps += equal(if (arm) 56 else 257, 0, 4)
        steps += load(32)
        steps += anyOf(WRITING, 0, 1)
        steps += give(NO)
        steps += give(YES)
        if (!arm) {
            steps += equal(2, 0, 4)
            steps += load(24)
            steps += anyOf(WRITING, 0, 1)
            steps += give(NO)
            steps += give(YES)
        }
        steps += give(YES)
        return steps
    }

    private const val NO_NEW_PRIVILEGES = 38L
    private const val O_PATH = 0x200000
    private const val O_CLOEXEC = 0x80000
    private const val READ = 1L shl 2
    private const val LIST = 1L shl 3

    /** O_WRONLY, O_RDWR, O_CREAT, O_TRUNC */
    private const val WRITING = 0x243L
    private const val YES = 0x7FFF0000L
    private const val NO = 0x00050000L or 1
    private const val UNKNOWN = 0x00050000L or 38

    private val SYSTEM = listOf("/usr", "/lib", "/lib64", "/etc", "/proc", "/sys", "/dev")

    /** The same numbers everywhere: pidfd_send_signal, io_uring, the new mount calls, pidfd_getfd, fchmodat2. */
    private val NEVER_BOTH = listOf(424, 425, 426, 427, 428, 429, 430, 431, 432, 438, 442, 452)

    private val NEVER_ARM = NEVER_BOTH + listOf(
        // Files: setxattr … fremovexattr, mknodat, mkdirat, unlinkat, symlinkat, linkat, renameat, umount2, mount, pivot_root
        5, 6, 7, 14, 15, 16, 33, 34, 35, 36, 37, 38, 39, 40, 41,
        // truncate, fallocate, chroot, fchmod, fchmodat, fchownat, fchown, utimensat, renameat2
        45, 47, 51, 52, 53, 54, 55, 88, 276,
        // Network: socket … shutdown, sendmsg, recvmsg, accept4, recvmmsg, sendmmsg
        198, 199, 200, 201, 202, 203, 206, 207, 208, 209, 210, 211, 212, 242, 243, 269,
        // Programs and other processes: execve, execveat, ptrace, process_vm_readv, process_vm_writev, unshare, setns, kill
        221, 281, 117, 270, 271, 97, 268, 129,
        // Keys, modules, bpf, userfaultfd, perf_event_open, name_to_handle_at, open_by_handle_at
        217, 218, 219, 105, 273, 280, 282, 241, 264, 265,
    )

    private val NEVER_X64 = NEVER_BOTH + listOf(
        188, 189, 190, 197, 198, 199, 133, 259, 83, 258, 84, 87, 263, 88, 266, 86, 265, 82, 264, 316, 166, 165, 155,
        76, 285, 161, 90, 91, 268, 92, 93, 94, 260, 132, 235, 280, 261, 85,
        41, 42, 43, 44, 45, 46, 47, 48, 49, 50, 53, 288, 299, 307,
        57, 58, 59, 322, 101, 310, 311, 272, 308, 62,
        248, 249, 250, 175, 313, 321, 323, 298, 303, 304,
    )
}
