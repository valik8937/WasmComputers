(module
  ;; Prints all prime numbers below 60 using trial division.
  (import "env" "print" (func $print (param i32 i32)))
  (memory (export "memory") 1)

  (data (i32.const 512) " ")
  (data (i32.const 520) "\0a")
  (data (i32.const 540) "Primes below 60:")

  (func $print_uint (param $n i32)
    (local $buf i32) (local $len i32)
    (local.set $buf (i32.const 1024))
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

  (func $is_prime (param $n i32) (result i32)
    (local $d i32)
    (if (i32.lt_u (local.get $n) (i32.const 2)) (then (return (i32.const 0))))
    (if (i32.eq (local.get $n) (i32.const 2)) (then (return (i32.const 1))))
    (if (i32.eqz (i32.rem_u (local.get $n) (i32.const 2))) (then (return (i32.const 0))))
    (local.set $d (i32.const 3))
    (block $done
      (loop $loop
        (br_if $done (i32.gt_u (i32.mul (local.get $d) (local.get $d)) (local.get $n)))
        (if (i32.eqz (i32.rem_u (local.get $n) (local.get $d)))
          (then (return (i32.const 0))))
        (local.set $d (i32.add (local.get $d) (i32.const 2)))
        (br $loop)))
    (i32.const 1))

  (func (export "run")
    (local $i i32)
    (call $print (i32.const 540) (i32.const 17))
    (local.set $i (i32.const 2))
    (block $done
      (loop $loop
        (br_if $done (i32.ge_u (local.get $i) (i32.const 60)))
        (if (call $is_prime (local.get $i))
          (then
            (call $print (i32.const 512) (i32.const 1))
            (call $print_uint (local.get $i))))
        (local.set $i (i32.add (local.get $i) (i32.const 1)))
        (br $loop)))
    (call $print (i32.const 520) (i32.const 1))))
