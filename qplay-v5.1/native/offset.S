/* Only for the user's Wave 7.2.21 v4 binary. Keep the original zero return
 * of its no-op Seek. Reuse the remainder of that logging routine to read
 * one small local parameter block in Select, using the original libc.
 * The controller publishes two little-endian uint32 values by atomic rename.
 * There are no URLs, credentials, or audio samples in that file.
 */
.syntax unified
.arm
.section .seek,"ax"
.global seek
seek:
    mov r0, #0
    bx lr
load_offsets:
    bl fopen_plt
    cmp r0, #0
    beq resume
    mov r5, r0
    mov r3, r0
    sub sp, sp, #8
    mov r0, sp
    mov r1, #8
    mov r2, #1
    bl fread_plt
    cmp r0, #1
    ldreq r1, [sp]
    ldreq r2, [sp,#4]
    add sp, sp, #8
    streq r1, [sp,#104]
    streq r2, [sp,#112]
    mov r0, r5
    bl fclose_plt
    b resume

.section .select,"ax"
    adr r0, path
    adr r1, mode
    b load_offsets
path: .asciz "/tmp/qplay_fix/offset"
mode: .asciz "r"
.balign 4
