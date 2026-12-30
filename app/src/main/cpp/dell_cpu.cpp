// SPDX-License-Identifier: GPL-3.0-or-later
// Compile the pinned upstream CPU implementation once, with a narrow host
// entry point to invalidate the decoded instruction cache after a ROM
// execution-shadow update. No upstream files are edited.
#include "CPU.cpp"

void dellInvalidateBatteryCode(ArmCpu* cpu) {
    icacheInvalRange(cpu->ic, 0x10019420, 6);
}
