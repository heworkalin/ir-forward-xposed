/* ir_emit: 通过 dlopen 加载小米原厂 legacy IR HAL (consumerir.lito.so)
 * 调用其 transmit() 发射红外。用法：
 *   ir_emit [-l <hal_lib_path>] <freq> <on1> <off1> <on2> <off2> ...
 * 或
 *   ir_emit [-l <hal_lib_path>] <freq>   （从 stdin 读 pattern，逗号/空格分隔）
 *
 * 默认 HAL 库路径: /vendor/lib64/hw/consumerir.lito.so
 * 注意: 从 App 私有目录(/data/data/...)启动时 linker namespace 不允许
 * /vendor/lib64，需用 -l 指向同目录下释放的库（/data 路径在 permitted 内）。
 */
#include <stdio.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <dlfcn.h>
#include <errno.h>

#define DEFAULT_HAL_LIB "/vendor/lib64/hw/consumerir.lito.so"

#define HARDWARE_MODULE_TAG 0x45534f4b
#define HARDWARE_DEVICE_TAG 0x4456494c

typedef struct hw_module_methods_t {
    int (*open)(const void* module, const char* id, void** device);
} hw_module_methods_t;

typedef struct hw_module_t {
    uint32_t tag;
    uint16_t module_api_version;
    uint16_t hal_api_version;
    const char* id;
    const char* name;
    const char* author;
    hw_module_methods_t* methods;
    void* dso;
    uint32_t reserved[32];
} hw_module_t;

typedef struct hw_device_t {
    uint32_t tag;
    uint32_t version;
    hw_module_t* module;
    uint32_t reserved[12];
    int (*close)(struct hw_device_t* device);
} hw_device_t;

typedef struct consumerir_device_t {
    uint32_t tag;              /* +0x00 */
    void* module;              /* +0x08 */
    char    pad[0x70 - 0x10];  /* +0x10 ~ +0x6f */
    void*   close_fn;          /* +0x70 */
    void*   transmit_fn;       /* +0x78 */
    void*   fn3;               /* +0x80 */
    void*   fn4;               /* +0x88 */
} consumerir_device_t;

int main(int argc, char** argv) {
    const char* hal_lib = DEFAULT_HAL_LIB;
    int argi = 1;
    // 解析 -l <path> 参数
    if (argc > 2 && strcmp(argv[1], "-l") == 0) {
        hal_lib = argv[2];
        argi = 3;
    }
    if (argc < argi + 1) {
        fprintf(stderr, "usage: ir_emit [-l <hal_lib>] <freq> <on1> <off1> ... | ir_emit [-l <hal_lib>] <freq> (stdin)\n");
        return 2;
    }
    int freq = atoi(argv[argi]);

    void* h = dlopen(hal_lib, RTLD_NOW);
    if (!h) { printf("dlopen(%s) fail: %s\n", hal_lib, dlerror()); return 1; }
    hw_module_t* mod = (hw_module_t*)dlsym(h, "HMI");
    if (!mod) { printf("HMI not found: %s\n", dlerror()); return 1; }
    printf("module: tag=0x%x id=%s name=%s api=%u\n",
           mod->tag, mod->id ? mod->id : "(null)",
           mod->name ? mod->name : "(null)", mod->hal_api_version);

    if (mod->tag != HARDWARE_MODULE_TAG) {
        printf("note: module tag 0x%x (non-legacy, continuing anyway)\n", mod->tag);
    }

    consumerir_device_t* dev = NULL;
    int r = mod->methods->open(mod, "transmitter", (void**)&dev);
    if (r != 0 || !dev) { printf("open fail r=%d\n", r); return 1; }
    printf("device: tag=0x%x\n", dev->tag);

    int (*transmit_fn)(void*, int, const int32_t*, int32_t) =
        (int (*)(void*, int, const int32_t*, int32_t))dev->transmit_fn;

    int32_t* pat = NULL;
    int n = 0;
    if (argc > argi + 1) {
        n = argc - argi - 1;
        pat = malloc(n * sizeof(int32_t));
        for (int i = 0; i < n; i++) pat[i] = atoi(argv[argi + 1 + i]);
    } else {
        // 从 stdin 读 pattern
        int cap = 256;
        pat = malloc(cap * sizeof(int32_t));
        char buf[64];
        while (fscanf(stdin, "%63s", buf) == 1) {
            if (n >= cap) { cap *= 2; pat = realloc(pat, cap * sizeof(int32_t)); }
            pat[n++] = atoi(buf);
        }
    }
    if (n == 0) { printf("no pattern\n"); return 2; }

    printf("transmit freq=%d n=%d -> ", freq, n);
    fflush(stdout);
    r = transmit_fn(dev, freq, pat, n);
    printf("ret=%d errno=%d\n", r, r ? errno : 0);
    return r == 0 ? 0 : 1;
}
