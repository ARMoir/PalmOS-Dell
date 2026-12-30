// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdint>
struct ArmCpu;
bool netLibTrap(ArmCpu* cpu, uint16_t trap);
void netLibReset();
