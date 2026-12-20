(module
  ;; Classic hello world using the env.print host import.
  (import "env" "print" (func $print (param i32 i32)))
  (memory (export "memory") 1)

  (data (i32.const 0)  "Hello from WebAssembly!\00")
  (data (i32.const 64) "Running on Chicory inside a Minecraft computer.\00")

  (func $puts (param $ptr i32)
    (local $len i32)
    (block $done
      (loop $scan
        (br_if $done (i32.eqz (i32.load8_u (i32.add (local.get $ptr) (local.get $len)))))
        (local.set $len (i32.add (local.get $len) (i32.const 1)))
        (br $scan)))
    (call $print (local.get $ptr) (local.get $len)))

  (func (export "run")
    (call $puts (i32.const 0))  (call $print (i32.const 192) (i32.const 1))
    (call $puts (i32.const 64)) (call $print (i32.const 192) (i32.const 1)))

  (data (i32.const 192) "\0a"))
