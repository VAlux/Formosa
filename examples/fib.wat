(module
  (func (export "run") (param $n i32) (result i32)
    (local $a i32) (local $b i32) (local $i i32) (local $next i32)
    i32.const 0
    local.set $a
    i32.const 1
    local.set $b
    local.get $n
    i32.const 1
    i32.le_s
    if (result i32)
      local.get $n
    else
      i32.const 2
      local.set $i
      block $exit
        loop $loop
          local.get $i
          local.get $n
          i32.gt_s
          br_if $exit
          local.get $a
          local.get $b
          i32.add
          local.set $next
          local.get $b
          local.set $a
          local.get $next
          local.set $b
          local.get $i
          i32.const 1
          i32.add
          local.set $i
          br $loop
        end
      end
      local.get $b
    end
  )
)
