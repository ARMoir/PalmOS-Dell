.syntax unified
.arm
.text
.global _start
_start:
 b main
 .word 0
 .word 0xfeedbeef
 .org 0x84
 .word 0x50765076
 .org 0x100
main:
 ldr r9, =0x20001008
 ldr r5, =0x20002000
 str r5, [r9, #-8]
 adr r6, stub
 str r6, [r5, #0x7d8]
 ldr sp, =0x20003000
 ldr r5, =0x20003020
 str r5, [sp, #4]
 add r5,r5,#1
 str r5,[sp,#8]
 mov r0,#0
 mov r1,#0
 mov r2,#0
 mov r3,#0
 adr lr, returned
 ldr r12,[r9,#-8]
 ldr pc,[r12,#0x7d8]
returned:
 str r0,[sp,#0x24]
 ldr r6, =0x30000200
 ldr r5, =0x20010000
 str r5,[r6]
 ldr r7, =960
 str r7,[r6,#4]
 mov r7,#4
 str r7,[r6,#8]
 ldr r7, =0x0000f800
 strh r7,[r5]
loop: b loop
stub:
 mov r0,#0
 bx lr
.ltorg
