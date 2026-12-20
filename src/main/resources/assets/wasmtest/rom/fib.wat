(module
  ;; Computes and prints the first 12 Fibonacci numbers.
  (import "env" "print" (func $print (param i32 i32)))
  (memory (export "memory") 1)

  (data (i32.const 512) " ")
  (data (i32.const 520) "\0a")
  (data (i32.const 540) "Fibonacci numbers 0..11:\0a")

  (func $print_uint (param $n i32)
    (local $buf i32) (local $len i32)
    (local.set $buf (i32.const 1024))
    (if (i32.eqz (local.get $n))
      (then
        (i32.store8 (local.get $buf) (i32.const 48))
        (call $print (local.get $buf) (i32.const 1))
        (return)))
    (block $done
      (loop $digits
        (br_if $done (i32.eqz (local.get $n)))
        (i32.store8 (i32.add (local.get $buf) (local.get $len))
          (i32.add (i32.const 48) (i32.rem_u (local.get $n) (i32.const 10))))
        (local.set $n (i32.div_u (local.get $n) (i32.const 10)))
        (local.set $len (i32.add (local.get $len) (i32.const 1)))
        (br $digits)))
    (block $out_done
      (loop $out
        (br_if $out_done (i32.eqz (local.get $len)))
        (local.set $len (i32.sub (local.get $len) (i32.const 1)))
        (call $print (i32.add (local.get $buf) (local.get $len)) (i32.const 1))
        (br $out))))

  (func (export "run")
    (local $a i32) (local $b i32) (local $t i32) (local $i i32)
    (call $print (i32.const 540) (i32.const 25))
    (local.set $a (i32.const 0))
    (local.set $b (i32.const 1))
    (local.set $i (i32.const 0))
    (block $done
      (loop $loop
        (br_if $done (i32.ge_u (local.get $i) (i32.const 12)))
        (if (i32.gt_u (local.get $i) (i32.const 0))
          (then (call $print (i32.const 512) (i32.const 1))))
        (call $print_uint (local.get $a))
        (local.set $t (i32.add (local.get $a) (local.get $b)))
        (local.set $a (local.get $b))
        (local.set $b (local.get $t))
        (local.set $i (i32.add (local.get $i) (i32.const 1)))
        (br $loop)))
    (call $print (i32.const 520) (i32.const 1))))
