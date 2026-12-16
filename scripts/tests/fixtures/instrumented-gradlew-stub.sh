#!/usr/bin/env bash
# Test fixture only: the runner contract test never builds or accesses Android devices.
# It records what the runner asked Gradle to build.
printf '%s\n' "$*" >> mock-gradle.txt
exit 0
