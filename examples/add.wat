 (module
   (func (export "run") (param i32) (param i32) (result i32)

     (i32.add (local.get 0) (local.get 1))
   )
 )


 (module
    (func $run (export "run") (param $a i32) (param $b i32) (result i32)
      (block $add
        (local.get $a)
        (i32.add (local.get $a) (local.get $b))
        (set_local $sum)
        (return (get_local $sum)))
    )
 )


 (module
   (func $add (param $a i32) (param $b i32) (result i32)
     (i32.add (local.get $a) (local.get $b))
   )
   (export "add" (func $add))
 )

