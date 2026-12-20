(module
  ;; OpenWASM BIOS - the built-in boot ROM stored in firmware on the BIOS flash drive.
  (import "env" "print" (func $print (param i32 i32)))
  (memory (export "memory") 1)

  (data (i32.const 0)   "OpenWASM BIOS v0.2\00")
  (data (i32.const 64)  "WebAssembly firmware on BIOS flash drive\00")
  (data (i32.const 128) "Booting WASM-OS shell...\00")
  (data (i32.const 192) "Ready. Type 'help' for commands, 'sysinfo' for hardware.\00")
  (data (i32.const 512) "\0a")

  (func $puts (param $ptr i32)
    (local $len i32)
    (block $done
      (loop $scan
        (br_if $done (i32.eqz (i32.load8_u (i32.add (local.get $ptr) (local.get $len)))))
        (local.set $len (i32.add (local.get $len) (i32.const 1)))
        (br $scan)))
    (call $print (local.get $ptr) (local.get $len)))

  (func $nl
    (call $print (i32.const 512) (i32.const 1)))

  (func (export "run")
    (call $puts (i32.const 0))   (call $nl)
    (call $puts (i32.const 64))  (call $nl)
    (call $puts (i32.const 128)) (call $nl)
    (call $puts (i32.const 192)) (call $nl)))
