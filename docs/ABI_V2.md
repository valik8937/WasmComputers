# WASM-OS Host ABI v2

## 1. Принципи

- **v1 не ламаємо.** Усі 27 поточних `env.*` імпортів і WASI preview1 зберігають назви,
  сигнатури й стару семантику (включно з `-1`, `-2` та `PeripheralDevice.ERR_*`).
  Старий `core.wasm` і далі запускається без змін.
- **v2 адитивний.** Нові функції мають суфікс `_v2` або нові імена
  (`abi_version`, `clock_mono_ms`, `sys_power`, `ev_pull`).
- `env.abi_version() -> i32` повертає `2`.
- Покажчики — `i32`-зміщення в linear memory; довжини/ємності — у байтах;
  рядки UTF-8; структури little-endian.
- Усі v2-функції перевіряють guest-пам'ять: вихід за межі або переповнення
  `ptr + len` → `EFAULT`; невалідний UTF-8 → `EINVAL`.
- Порядок перевірок: guest-пам'ять (`EFAULT`) → довжина шляху (`ENAMETOOLONG`) →
  `argc`/`argv` (`E2BIG`) → невалідні аргументи (`EINVAL`) → помилки ФС/пристрою.
- v2-функції ніколи не повертають `-1` замість errno.

## 2. Errno

| Код | Значення | Коли |
|---|---|---|
| `ENOENT` | `-100` | немає файлу/теки/програми |
| `EEXIST` | `-101` | вже існує |
| `ENOSPC` | `-102` | диск/таблиця дескрипторів/вузли заповнені |
| `EROFS` | `-103` | read-only система або захищений шлях |
| `EISDIR` | `-104` | очікувався файл, а це тека |
| `ENOTDIR` | `-105` | компонент шляху не тека |
| `EINVAL` | `-106` | невалідні аргументи/прапорці/режим |
| `EBADF` | `-107` | неіснуючий/несумісний fd |
| `ENAMETOOLONG` | `-108` | шлях довший за ліміт |
| `EFBIG` | `-109` | файл більший за ліміт |
| `EINTR` | `-110` | перервано (зокрема Ctrl+C для дочірнього процесу) |
| `EFAULT` | `-111` | невалідний guest-покажчик/діапазон |
| `ENOTEMPTY` | `-112` | видалення непорожньої теки |
| `EIO` | `-113` | помилка виконання дочірньої програми |
| `ENODEV` | `-114` | немає пристрою в слоті |
| `ENOSYS` | `-115` | функція/керування живленням не підтримується |
| `E2BIG` | `-116` | перевищено `argc`/розмір `argv`/глибину `sys_exec` |
| `ERANGE` | `-117` | буфер замалий / результат не влазить |
| `ETIMEDOUT` | `-118` | watchdog зупинив процес за CPU-спін |
| `EBUSY` | `-119` | ресурс зайнятий (захищений mount, `/tmp`, корінь) |

## 3. Ліміти

| Константа | Значення |
|---|---|
| `ABI_VERSION` | `2` |
| `MAX_PATH_BYTES` | `256` байт |
| `MAX_ARGC` | `32` |
| `MAX_ARGV_BYTES` | `8192` байт (сума UTF-8 байтів аргументів без NUL) |
| `MAX_EXEC_DEPTH` | `4` |
| `MAX_EVENT_PASTE_BYTES` | `4096` байт на одну подію |
| `CPU_SPIN_LIMIT_MS` | `5000` мс безперервного CPU-часу |
| `MAX_IO_CHUNK_BYTES` | `VirtualFileSystem.MAX_FILE_SIZE` = `8 MiB` |
| `EVENT_HEADER_SIZE` | `8` байт |
| Ємність черги подій | `1024` подій (при переповненні відкидається найстаріша) |
| `MAX_FDS` | `64` |
| `STAT_V2_SIZE` | `16` байт |
| `DEV_INFO_V2_SIZE` | `80` байт |
| `DEV_INFO_NAME_MAX` | `64` байт |

## 4. Нові v2-імпорти

| Імпорт | Сигнатура | Повертає / поведінка |
|---|---|---|
| `abi_version` | `() -> i32` | `2` |
| `clock_mono_ms` | `() -> i64` | монотонні мілісекунди від старту сесії/комп'ютера; не залежить від системного часу, не зменшується |
| `sys_power` | `(cmd: i32) -> i32` | `0` = shutdown, `1` = reboot; `0` — запит прийнято й поставлено в чергу на server thread; `EINVAL`/`ENOSYS` |
| `ev_pull` | `(timeout_ms: i32, out_ptr: i32, out_cap: i32) -> i32` | одна сира подія: `>0` байт записано, `0` — таймаут, `<0` — errno; `timeout_ms==0` неблокуючий, `>0` — до таймауту, `<0` — нескінченно |
| `argv_v2` | `(index: i32, out_ptr: i32, out_cap: i32) -> i32` | байти аргументу або errno; `ERANGE`, якщо не влазить (без часткового запису) |
| `fs_open_v2` | `(path_ptr, path_len, flags) -> i32` | `fd >= 0` або `-errno`; прапорці `READ=1, WRITE=2, CREATE=4, TRUNC=8, APPEND=16` |
| `fd_read_v2` | `(fd, out_ptr, len) -> i32` | кількість прочитаних байтів (0 на EOF) або `-errno`; range-read |
| `fd_write_v2` | `(fd, data_ptr, len) -> i32` | кількість записаних байтів або `-errno`; range-write |
| `fs_seek_v2` | `(fd, offset: i32, whence: i32) -> i32` | нова позиція або `-errno`; `SEEK_SET=0, SEEK_CUR=1, SEEK_END=2` |
| `fd_close_v2` | `(fd) -> i32` | `0` або `EBADF` |
| `fs_stat_v2` | `(path_ptr, path_len, out_ptr, out_cap) -> i32` | `0` або `-errno`; пише 16-байтну `StatV2`; `out_cap < 16` → `ERANGE` |
| `fs_readdir_v2` | `(path_ptr, path_len, out_ptr, out_cap) -> i32` | кількість байтів newline-списку або `-errno`; при замалому буфері `ERANGE` без часткового запису |
| `fs_mkdir_v2` | `(path_ptr, path_len) -> i32` | `0` або `-errno` |
| `fs_unlink_v2` | `(path_ptr, path_len) -> i32` | `0` або `-errno`; файл або порожня тека; непорожня → `ENOTEMPTY` |
| `fs_rename_v2` | `(src_ptr, src_len, dst_ptr, dst_len) -> i32` | `0` або `-errno`; семантика як у `ComputerFilesystem.move` |
| `cwd_get_v2` | `(out_ptr, out_cap) -> i32` | байти або `-errno`; без тихого обрізання |
| `cwd_set_v2` | `(path_ptr, path_len) -> i32` | `0` або `-errno` |
| `sys_exec_v2` | `(path_ptr, path_len, argv_ptr, argc) -> i32` | `0` успіх; `EINTR` — дитину перервано Ctrl+C; `ETIMEDOUT` — дитину зупинив watchdog; `ENOENT`, `E2BIG`, `EIO`, `EINVAL`, `EFAULT`, `ENAMETOOLONG` |
| `sys_compile_wat_v2` | `(src_ptr, src_len, dst_ptr, dst_len, err_ptr, err_cap) -> i32` | `0` або `-errno`; текст помилки в `err` best-effort |
| `dev_info_v2` | `(slot, out_ptr, out_cap) -> i32` | `0` або `-errno`; пише 80-байтну `DevInfoV2` |
| `dev_ioctl_v2` | `(slot, cmd, req_ptr, req_len, resp_ptr, resp_cap) -> i32` | довжина відповіді або `-errno`; `ERR_*` мапиться в errno, device-specific негативні коди поза `-100..-119` проходять як є |
| `dev_poll_v2` | `(slot, out_ptr, out_cap) -> i32` | `0` — немає події; `>0` — байти; `<0` — errno; при `ERANGE` подія лишається в черзі |

`argc`, `print`, `dev_count`, `clock_ms`, `sleep_ms` та решта v1-імпортів залишаються без змін.
`sleep_ms(ms > 0)` і `ev_pull(timeout_ms != 0)` є точками «yield» для watchdog.

### Мапінг `PeripheralDevice.ERR_*` у v2

| v1 код | v2 errno |
|---|---|
| `ERR_NO_DEVICE (-1)` | `ENODEV (-114)` |
| `ERR_UNSUPPORTED (-2)` | `ENOSYS (-115)` |
| `ERR_BUFFER_TOO_SMALL (-3)` | `ERANGE (-117)` |
| `ERR_INVALID_ARG (-4)` | `EINVAL (-106)` |

Інші негативні коди (наприклад, `NetDevice` `-10..-13`) повертаються як є.

## 5. Бінарні структури

### `StatV2` — 16 байт

```text
offset 0:  u64 size      // розмір файлу; 0 для теки
offset 8:  u32 flags     // bit0 = IS_DIR (1), bit1 = WRITABLE (2)
offset 12: u32 reserved  // 0
```

`WRITABLE` обчислюється через `ComputerFilesystem.isWritable(resolvedPath)`.

### `DevInfoV2` — 80 байт

```text
offset 0:  u32 type      // PeripheralDevice.TYPE_*
offset 4:  u32 abi       // abiVersion()
offset 8:  u32 status    // status()
offset 12: u32 name_len  // 0..64
offset 16: u8  name[64]  // UTF-8, решта нулі
```

`name` обрізається до 64 UTF-8 байт без розриву символу; `name_len` містить
фактичну кількість байтів.

## 6. `ev_pull` і сирі події

Одна подія = 8-байтний заголовок + payload + zero-padding до кратності 4:

```text
u32 type;
u32 payload_len;
u8  payload[payload_len];
u8  padding[0..3];
```

| `type` | Назва | Payload |
|---|---|---|
| `1` | `EV_KEY_DOWN` | `i32 key_code, i32 scancode, u32 modifiers` (12 байт) |
| `2` | `EV_CHAR` | `u32 codepoint` (4 байти) |
| `3` | `EV_PASTE` | UTF-8 байти, до 4096 байт |
| `4` | `EV_SCROLL` | `i32 delta` (4 байти; додатне = вгору) |
| `5` | `EV_RESIZE` | `i32 width, i32 height` (8 байт) |
| `6` | `EV_INTERRUPT` | порожній |

`modifiers`: `SHIFT=1`, `CTRL=2`, `ALT=4`, `SUPER=8` (як у GLFW).

Правила `ev_pull`:

- `timeout_ms == 0` — неблокуючий, watchdog **не** скидає;
- `timeout_ms > 0` / `< 0` — процес спить; watchdog-бюджет скидається в 0 і час
  очікування не зараховується;
- якщо `out_cap` замалий для закодованої події → `ERANGE`, подія **не знімається**
  з черги;
- якщо прийшов `EV_INTERRUPT`, він доставляється звичайною подією.

## 7. Процеси, watchdog, переривання, живлення

- Кожен процес у дереві `sys_exec` має власний `RunGuard` і власний запис у watchdog.
  Спільними лишаються ФС, `cwd`, fd-таблиця, пристрої, черга подій і сесія.
- `sys_exec_v2` створює дочірній `RunGuard` через `parent.newChild()`; дочірній процес
  реєструється в `ExecutionSession`. Глибина вкладеності — `MAX_EXEC_DEPTH = 4`.
  Перевищення глибини → `E2BIG`.
- **Ctrl+C / `ExecutionSession.interrupt()`:**
  - якщо є активна дитина — скасовується тільки вона (`CancelReason.INTERRUPTED`);
    батьківський `sys_exec_v2` повертає `EINTR`, батько продовжує роботу;
  - якщо активної дитини немає — top-level процес не вбивається, а отримує подію
    `EV_INTERRUPT` і прокидається з `ev_pull`; якщо активного top-level процесу немає,
    подія не накопичується;
  - root cancel (power off / reboot / generation change) скасовує все дерево.
- **Watchdog:**
  - `CPU_SPIN_LIMIT_MS = 5000` мс безперервного CPU-часу на процес;
  - бюджет скидається в 0 при вході в `ev_pull(timeout_ms != 0)`, `sleep_ms(ms > 0)`
    і при очікуванні завершення дочірнього `sys_exec_v2`;
  - `ev_pull(0)` і `sleep_ms(0)` бюджет **не** скидають;
  - при перевищенні скасовується тільки цей процес (`CancelReason.TIMED_OUT`);
    для дитини батько отримує `ETIMEDOUT`;
  - фіксований `MAX_PROGRAM_MILLIS` у `ComputerCaseBlockEntity` прибирається.
- **`sys_power`:** не викликає `powerOff()`/`reboot()` напряму з worker-потоку; ставить
  запит у чергу на server thread, повертає `0`, а фактичне перемикання живлення
  скасовує поточний запуск. У Фазі 1 `isHostSideCommand` і `Shell.java` ще не
  видаляються — це Фаза 4.

## 8. Range I/O і продуктивність ФС

- `VirtualFileSystem`:
  - `readRange(path, offset, length)` читає лише потрібний зріз без `clone()` усього файлу;
  - `writeRange(path, offset, data)` у межах наявного розміру змінює тільки діапазон;
    при розширенні робить один `Arrays.copyOf` (нулі до `offset`), перевіряє
    `MAX_FILE_SIZE` і `capacityBytes` та ставить `dirty = true` (створення нових
    файлів/вузлів — через `writeFileResult`, який перевіряє `MAX_NODES`/`MAX_CHILDREN`);
  - старі `readFile`/`writeFile`/`String`-методи залишаються для сумісності.
- `ComputerFilesystem`:
  - typed-обгортки для system tree / tmpfs / mounted drives з errno-мапінгом;
  - старі методи з `String`-помилками делегують у typed-ядро;
  - `fs_stat_v2` бере `size`, `isDirectory`, `isWritable` з одного resolved-шляху.
- `FdTable`:
  - v1 `read`/`write` зберігають `null`/`-1`, але працюють через range-I/O;
  - v2-методи повертають кількість байтів або errno; `openResult`/`readResult`/
    `writeResult`/`seekResult`/`closeResult` використовують typed-помилки;
  - таблиця дескрипторів повна → `ENOSPC`.

## 9. Зарезервовано на Фазу 2

Наступні елементи вважаються частиною майбутнього розширення ABI v2 і **не реалізовані**
у Фазі 1:

- `env.gpu_*`: `size`, `set_fg`, `set_bg`, `set_text`, `fill`, `copy`, `set_cursor`;
- серверний `GpuScreenBuffer` (`W x H` комірок);
- `TerminalDeltaPacket` із `seq`;
- сирий ввід у `TerminalScreen` (`key_down`, `char`, `paste`, `scroll`, `resize`,
  `interrupt`), розділення `Ctrl+C` і `Ctrl+Shift+C`.

Назви `env.gpu_*` зарезервовані; їхні точні сигнатури будуть зафіксовані окремим
розділом у Фазі 2 без зміни вже реалізованих v2-імпортів.
