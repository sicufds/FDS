ENTRY(_start)
PHDRS { text PT_LOAD FLAGS(5); ro PT_LOAD FLAGS(4); data PT_LOAD FLAGS(6); stack PT_GNU_STACK FLAGS(6); }
SECTIONS {
  . = 0x2000000000;
  .stub : { *(.stub) } :text
  .text : { *(.text .text.*) } :text
  . = ALIGN(0x10000);
  .rodata : { *(.rodata .rodata.*) } :ro
  . = ALIGN(0x10000);
  .data : { *(.data .data.*) } :data
  .bss : { *(.bss .bss.* COMMON) } :data
  /DISCARD/ : { *(.comment) *(.note*) *(.eh_frame*) *(.ARM.exidx*) }
}
