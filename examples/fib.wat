(module
  (func $fib (export "run") (param $n i32) (result i32)
    (local $a i32)
    (local $b i32)
    (local.set $a (i32.const 0))
    (local.set $b (i32.const 1))
    (loop $loop
      (if (i32.eq (local.get $n) (i32.const 0))
        (then (return (local.get $a)))
        (else
          (local.set $a (local.get $b))
          (local.set $b (i32.add (local.get $a) (local.get $b)))
          (br_if $loop (i32.gt_s (local.get $n) (i32.const 1))))))
    (return (local.get $a))
  )
)