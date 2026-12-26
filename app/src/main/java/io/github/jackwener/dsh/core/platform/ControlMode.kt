package io.github.jackwener.dsh.core.platform

/**
 * The user's choice of the phone-control channel (设置 → 手机操控).
 *
 * - [Auto] keeps the product priority: shell (Shizuku, else DSH's ADB) for execution and
 *   `uiautomator` structure, accessibility for the structure/diff observer, OCR last.
 * - [Shizuku] and [Adb] use that shell channel as the whole screen channel; accessibility is not
 *   required (and is not silently used as a fallback).
 * - [Accessibility] uses the accessibility service as the whole screen channel; screen tools do
 *   not depend on Shizuku/ADB. Non-screen shell tools still follow the automatic channel.
 *
 * A mode is only a channel preference: approvals, argsDigest, ScreenPrivacy, screen focus checks
 * and the untrusted-content marking are identical in every mode.
 */
enum class ControlMode(val id: String) {
    Auto("auto"),
    Shizuku("shizuku"),
    Adb("adb"),
    Accessibility("accessibility");

    /** Whether screen tools may use the shell user (Shizuku/ADB) in this mode. */
    val shellScreen: Boolean get() = this != Accessibility

    /** Whether screen tools may use the accessibility service in this mode. */
    val a11yScreen: Boolean get() = this != Shizuku && this != Adb

    /** Whether the background (virtual display) screen may be created; it needs Shizuku. */
    val backgroundScreen: Boolean get() = this == Auto || this == Shizuku

    companion object {
        fun of(raw: String?): ControlMode = entries.firstOrNull { it.id == raw } ?: Auto
    }
}
