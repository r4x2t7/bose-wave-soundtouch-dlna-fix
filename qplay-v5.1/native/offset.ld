ENTRY(seek)
fopen_plt = 0xf9230;
fread_plt = 0xf94dc;
fclose_plt = 0xf9950;
resume = 0x141b58;
SECTIONS {
 .seek 0x132104 : { *(.seek) }
 .select 0x141b30 : { *(.select) }
 ASSERT(SIZEOF(.seek) <= 92, "seek block overflow")
 ASSERT(SIZEOF(.select) <= 40, "select block overflow")
}
