(module
  (type (;0;) (func (result i32)))
  (type (;1;) (func (param i32 i32 i32) (result i32)))
  (type (;2;) (func (param i32 i32)))
  (type (;3;) (func (param i32 i32 i32 i32 i32 i32) (result i32)))
  (type (;4;) (func (param i32) (result i32)))
  (type (;5;) (func))
  (type (;6;) (func (param i32 i32) (result i32)))
  (type (;7;) (func (param i32)))
  (import "env" "dev_count" (func (;0;) (type 0)))
  (import "env" "dev_info" (func (;1;) (type 1)))
  (import "env" "print" (func (;2;) (type 2)))
  (import "env" "argc" (func (;3;) (type 0)))
  (import "env" "argv" (func (;4;) (type 1)))
  (import "env" "dev_poll" (func (;5;) (type 1)))
  (import "env" "dev_ioctl" (func (;6;) (type 3)))
  (import "env" "sleep_ms" (func (;7;) (type 4)))
  (func (;8;) (type 5)
    (local i32 i32 i32 i32 i32 i32 i32)
    global.get 0
    i32.const 592
    i32.sub
    local.tee 0
    global.set 0
    block  ;; label = @1
      block  ;; label = @2
        block  ;; label = @3
          call 0
          local.tee 1
          i32.const 1
          i32.lt_s
          br_if 0 (;@3;)
          local.get 0
          i32.const 80
          i32.add
          i32.const 6
          i32.or
          local.set 2
          i32.const 0
          local.set 3
          loop  ;; label = @4
            i32.const 0
            local.set 4
            loop  ;; label = @5
              local.get 0
              i32.const 80
              i32.add
              local.get 4
              i32.add
              i32.const 0
              i32.store8
              local.get 4
              i32.const 1
              i32.add
              local.tee 4
              i32.const 256
              i32.ne
              br_if 0 (;@5;)
            end
            block  ;; label = @5
              local.get 3
              local.get 0
              i32.const 80
              i32.add
              i32.const 255
              call 1
              local.tee 4
              i32.const 255
              i32.gt_u
              br_if 0 (;@5;)
              local.get 0
              i32.const 80
              i32.add
              local.get 4
              i32.add
              i32.const 0
              i32.store8
            end
            block  ;; label = @5
              local.get 4
              i32.const 1
              i32.lt_s
              br_if 0 (;@5;)
              local.get 0
              i32.load8_u offset=80
              i32.const 116
              i32.ne
              br_if 0 (;@5;)
              local.get 0
              i32.load8_u offset=81
              i32.const 255
              i32.and
              i32.const 121
              i32.ne
              br_if 0 (;@5;)
              local.get 0
              i32.load8_u offset=82
              i32.const 255
              i32.and
              i32.const 112
              i32.ne
              br_if 0 (;@5;)
              local.get 0
              i32.load8_u offset=83
              i32.const 255
              i32.and
              i32.const 101
              i32.ne
              br_if 0 (;@5;)
              local.get 0
              i32.load8_u offset=84
              i32.const 255
              i32.and
              i32.const 61
              i32.ne
              br_if 0 (;@5;)
              local.get 0
              i32.load8_u offset=85
              local.tee 4
              i32.const -58
              i32.add
              i32.const 255
              i32.and
              i32.const 246
              i32.lt_u
              br_if 0 (;@5;)
              i32.const 0
              local.set 5
              local.get 2
              local.set 6
              loop  ;; label = @6
                local.get 5
                i32.const 10
                i32.mul
                local.get 4
                i32.const -48
                i32.add
                i32.const 255
                i32.and
                i32.add
                local.set 5
                local.get 6
                i32.load8_u
                local.set 4
                local.get 6
                i32.const 1
                i32.add
                local.set 6
                local.get 4
                i32.const -48
                i32.add
                i32.const 255
                i32.and
                i32.const 10
                i32.lt_u
                br_if 0 (;@6;)
              end
              local.get 5
              i32.const 2
              i32.eq
              br_if 3 (;@2;)
            end
            local.get 3
            i32.const 1
            i32.add
            local.tee 3
            local.get 1
            i32.ne
            br_if 0 (;@4;)
          end
        end
        i32.const 65736
        i32.const 21
        call 2
        br 1 (;@1;)
      end
      call 3
      local.set 5
      i32.const 0
      local.set 6
      local.get 0
      i32.const 0
      i32.store8 offset=16
      block  ;; label = @2
        block  ;; label = @3
          local.get 5
          i32.const 2
          i32.lt_s
          br_if 0 (;@3;)
          i32.const 0
          local.set 4
          loop  ;; label = @4
            local.get 0
            i32.const 16
            i32.add
            local.get 4
            i32.add
            i32.const 0
            i32.store8
            local.get 4
            i32.const 1
            i32.add
            local.tee 4
            i32.const 64
            i32.ne
            br_if 0 (;@4;)
          end
          block  ;; label = @4
            i32.const 1
            local.get 0
            i32.const 16
            i32.add
            i32.const 63
            call 4
            local.tee 4
            i32.const 63
            i32.gt_u
            br_if 0 (;@4;)
            local.get 0
            i32.const 16
            i32.add
            local.get 4
            i32.add
            i32.const 0
            i32.store8
          end
          local.get 0
          i32.const 16
          i32.add
          i32.const 65536
          call 9
          i32.eqz
          br_if 1 (;@2;)
        end
        loop  ;; label = @3
          block  ;; label = @4
            local.get 3
            local.get 0
            i32.const 80
            i32.add
            i32.const 512
            call 5
            local.tee 4
            i32.const -1
            i32.gt_s
            br_if 0 (;@4;)
            i32.const 65614
            i32.const 12
            call 2
            local.get 4
            call 10
            i32.const 65756
            i32.const 1
            call 2
            br 3 (;@1;)
          end
          block  ;; label = @4
            local.get 4
            i32.eqz
            br_if 0 (;@4;)
            i32.const 65627
            i32.const 10
            call 2
            local.get 0
            i32.const 80
            i32.add
            local.get 4
            call 2
            i32.const 65756
            i32.const 1
            call 2
            local.get 6
            i32.const 1
            i32.add
            local.tee 6
            i32.const 16
            i32.ne
            br_if 1 (;@3;)
            br 3 (;@1;)
          end
        end
        local.get 6
        br_if 1 (;@1;)
        i32.const 65704
        i32.const 13
        call 2
        br 1 (;@1;)
      end
      block  ;; label = @2
        local.get 0
        i32.const 16
        i32.add
        i32.const 65544
        call 9
        i32.eqz
        br_if 0 (;@2;)
        local.get 3
        i32.const 3
        i32.const 65561
        i32.const 23
        local.get 0
        i32.const 80
        i32.add
        i32.const 64
        call 6
        local.set 4
        i32.const 65549
        i32.const 9
        call 2
        local.get 4
        call 10
        i32.const 65638
        i32.const 3
        call 2
        i32.const 65561
        i32.const 23
        call 2
        i32.const 65756
        i32.const 1
        call 2
        br 1 (;@1;)
      end
      block  ;; label = @2
        local.get 0
        i32.const 16
        i32.add
        i32.const 65539
        call 9
        br_if 0 (;@2;)
        i32.const 65666
        i32.const 37
        call 2
        br 1 (;@1;)
      end
      i32.const 3000
      local.set 4
      local.get 0
      i32.const 3000
      i32.store offset=12
      block  ;; label = @2
        local.get 5
        i32.const 2
        i32.eq
        br_if 0 (;@2;)
        block  ;; label = @3
          block  ;; label = @4
            i32.const 2
            local.get 0
            i32.const 80
            i32.add
            i32.const 32
            call 11
            i32.const 1
            i32.lt_s
            br_if 0 (;@4;)
            local.get 0
            i32.const 80
            i32.add
            local.get 0
            i32.const 12
            i32.add
            call 12
            br_if 1 (;@3;)
          end
          i32.const 65642
          i32.const 23
          call 2
          br 2 (;@1;)
        end
        local.get 0
        i32.load offset=12
        local.set 4
      end
      local.get 3
      local.get 4
      call 13
    end
    local.get 0
    i32.const 592
    i32.add
    global.set 0)
  (func (;9;) (type 6) (param i32 i32) (result i32)
    (local i32 i32 i32)
    block  ;; label = @1
      block  ;; label = @2
        block  ;; label = @3
          local.get 0
          i32.load8_u
          local.tee 2
          br_if 0 (;@3;)
          i32.const 0
          local.set 3
          br 1 (;@2;)
        end
        local.get 0
        i32.const 1
        i32.add
        local.set 4
        i32.const 0
        local.set 0
        loop  ;; label = @3
          block  ;; label = @4
            local.get 1
            local.get 0
            i32.add
            i32.load8_u
            local.tee 3
            br_if 0 (;@4;)
            local.get 0
            local.set 3
            br 3 (;@1;)
          end
          block  ;; label = @4
            local.get 2
            i32.const 255
            i32.and
            local.get 3
            i32.eq
            br_if 0 (;@4;)
            i32.const 0
            return
          end
          local.get 4
          local.get 0
          i32.add
          local.set 2
          local.get 0
          i32.const 1
          i32.add
          local.tee 3
          local.set 0
          local.get 2
          i32.load8_u
          local.tee 2
          br_if 0 (;@3;)
        end
      end
      i32.const 0
      local.set 2
    end
    local.get 2
    i32.const 255
    i32.and
    local.get 1
    local.get 3
    i32.add
    i32.load8_u
    i32.eq)
  (func (;10;) (type 7) (param i32)
    (local i32 i32 i32 i32 i32)
    global.get 0
    i32.const 32
    i32.sub
    local.tee 1
    global.set 0
    block  ;; label = @1
      block  ;; label = @2
        block  ;; label = @3
          local.get 0
          i32.const -1
          i32.gt_s
          br_if 0 (;@3;)
          i32.const 65559
          i32.const 1
          call 2
          i32.const 0
          local.get 0
          i32.sub
          local.set 0
          br 1 (;@2;)
        end
        local.get 0
        br_if 0 (;@2;)
        local.get 1
        i32.const 48
        i32.store8 offset=16
        i32.const 1
        local.set 2
        br 1 (;@1;)
      end
      i32.const 0
      local.set 2
      loop  ;; label = @2
        local.get 1
        local.get 2
        i32.add
        local.get 0
        local.get 0
        i32.const 10
        i32.div_u
        local.tee 3
        i32.const 10
        i32.mul
        i32.sub
        i32.const 48
        i32.or
        i32.store8
        local.get 2
        i32.const 1
        i32.add
        local.set 2
        local.get 0
        i32.const 9
        i32.gt_u
        local.set 4
        local.get 3
        local.set 0
        local.get 4
        br_if 0 (;@2;)
      end
      local.get 2
      i32.const -1
      i32.add
      local.set 4
      local.get 1
      i32.const -1
      i32.add
      local.set 5
      local.get 1
      i32.const 16
      i32.add
      local.set 0
      local.get 2
      local.set 3
      loop  ;; label = @2
        local.get 0
        local.get 5
        local.get 3
        i32.add
        i32.load8_u
        i32.store8
        local.get 0
        i32.const 1
        i32.add
        local.set 0
        local.get 3
        i32.const -1
        i32.add
        local.set 3
        local.get 4
        i32.const -1
        i32.add
        local.tee 4
        i32.const -1
        i32.ne
        br_if 0 (;@2;)
      end
    end
    local.get 1
    i32.const 16
    i32.add
    local.get 2
    call 2
    local.get 1
    i32.const 32
    i32.add
    global.set 0)
  (func (;11;) (type 1) (param i32 i32 i32) (result i32)
    (local i32)
    i32.const 0
    local.set 3
    loop  ;; label = @1
      local.get 1
      local.get 3
      i32.add
      i32.const 0
      i32.store8
      local.get 2
      local.get 3
      i32.const 1
      i32.add
      local.tee 3
      i32.ne
      br_if 0 (;@1;)
    end
    block  ;; label = @1
      local.get 0
      local.get 1
      local.get 2
      i32.const -1
      i32.add
      call 4
      local.tee 3
      local.get 2
      i32.ge_u
      br_if 0 (;@1;)
      local.get 1
      local.get 3
      i32.add
      i32.const 0
      i32.store8
    end
    local.get 3)
  (func (;12;) (type 6) (param i32 i32) (result i32)
    (local i32 i32 i32)
    block  ;; label = @1
      local.get 0
      i32.load8_u
      local.tee 2
      br_if 0 (;@1;)
      i32.const 0
      return
    end
    local.get 0
    i32.const 1
    i32.add
    local.set 3
    i32.const 0
    local.set 4
    i32.const 0
    local.set 0
    block  ;; label = @1
      loop  ;; label = @2
        local.get 2
        i32.const -58
        i32.add
        i32.const 255
        i32.and
        i32.const 246
        i32.lt_u
        br_if 1 (;@1;)
        local.get 0
        i32.const 429496729
        i32.gt_u
        br_if 1 (;@1;)
        block  ;; label = @3
          local.get 0
          i32.const 429496729
          i32.ne
          br_if 0 (;@3;)
          local.get 2
          i32.const 255
          i32.and
          i32.const 53
          i32.gt_u
          br_if 2 (;@1;)
        end
        local.get 0
        i32.const 10
        i32.mul
        local.get 2
        i32.const -48
        i32.add
        i32.const 255
        i32.and
        i32.add
        local.set 0
        local.get 3
        i32.load8_u
        local.set 2
        local.get 3
        i32.const 1
        i32.add
        local.set 3
        local.get 2
        br_if 0 (;@2;)
      end
      local.get 1
      local.get 0
      i32.store
      i32.const 1
      local.set 4
    end
    local.get 4)
  (func (;13;) (type 2) (param i32 i32)
    (local i32 i32 i32)
    global.get 0
    i32.const 512
    i32.sub
    local.tee 2
    global.set 0
    i32.const 65585
    i32.const 22
    call 2
    local.get 0
    call 10
    i32.const 65608
    i32.const 5
    call 2
    local.get 1
    call 10
    i32.const 65728
    i32.const 7
    call 2
    block  ;; label = @1
      block  ;; label = @2
        local.get 1
        i32.eqz
        br_if 0 (;@2;)
        i32.const 0
        local.set 3
        loop  ;; label = @3
          block  ;; label = @4
            local.get 0
            local.get 2
            i32.const 512
            call 5
            local.tee 4
            i32.const 1
            i32.lt_s
            br_if 0 (;@4;)
            i32.const 65627
            i32.const 10
            call 2
            local.get 2
            local.get 4
            call 2
            i32.const 65756
            i32.const 1
            call 2
            br 3 (;@1;)
          end
          block  ;; label = @4
            local.get 4
            i32.const -1
            i32.gt_s
            br_if 0 (;@4;)
            i32.const 65614
            i32.const 12
            call 2
            local.get 4
            call 10
            i32.const 65756
            i32.const 1
            call 2
            br 3 (;@1;)
          end
          i32.const 50
          call 7
          i32.const -1
          i32.le_s
          br_if 2 (;@1;)
          local.get 3
          i32.const 50
          i32.add
          local.tee 3
          local.get 1
          i32.lt_u
          br_if 0 (;@3;)
        end
      end
      i32.const 65718
      i32.const 9
      call 2
    end
    local.get 2
    i32.const 512
    i32.add
    global.set 0)
  (table (;0;) 1 1 funcref)
  (memory (;0;) 2)
  (global (;0;) (mut i32) (i32.const 65536))
  (export "memory" (memory 0))
  (export "run" (func 8))
  (data (;0;) (i32.const 65536) "rx\00wait\00send\00Sent (rc=\00-\00\d0\9f\d1\80\d0\b8\d0\b2\d1\96\d1\82, \d1\81\d0\b2\d1\96\d1\82!\00Waiting on radio slot \00 for \00Poll error: \00Received: \00): \00usage: hello wait [ms]\0a\00usage: hello [rx | send | wait [ms]]\0a\00Queue empty.\0a\00Timeout.\0a\00 ms...\0a\00No radio card found!\0a\00"))
