(module
  ;; Prints the arguments passed after the program name: `run echo hello world`
  (import "env" "print" (func $print (param i32 i32)))
  (import "env" "argc" (func $argc (result i32)))
  (import "env" "argv" (func $argv (param i32 i32 i32) (result i32)))
  (memory (export "memory") 1)

  (data (i32.const 512) " ")
  (data (i32.const 520) "\0a")
  (data (i32.const 530) "(no arguments)")

  (func (export "run")
    (local $i i32) (local $n i32) (local $len i32)
    (local.set $n (call $argc))
    (if (i32.lt_u (local.get $n) (i32.const 2))
      (then
        (call $print (i32.const 530) (i32.const 14))
        (call $print (i32.const 520) (i32.const 1))
        (return)))
    (local.set $i (i32.const 1))
    (block $done
      (loop $loop
        (br_if $done (i32.ge_u (local.get $i) (local.get $n)))
        (if (i32.gt_u (local.get $i) (i32.const 1))
          (then (call $print (i32.const 512) (i32.const 1))))
        (local.set $len (call $argv (local.get $i) (i32.const 1024) (i32.const 512)))
        (if (i32.gt_u (local.get $len) (i32.const 0))
          (then (call $print (i32.const 1024) (local.get $len))))
        (local.set $i (i32.add (local.get $i) (i32.const 1)))
        (br $loop)))
    (call $print (i32.const 520) (i32.const 1))))
