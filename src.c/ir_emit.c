/* ir_emit: 通过 dlopen 加载小米原厂 legacy IR HAL (consumerir.lito.so)
 * 调用其 transmit() 发射红外。用法：
 *   ir_emit <freq> <on1> <off1> <on2> <off2> ...
 * 或
 *   ir_emit <freq>   （从 stdin 读 pattern，逗号/空格分隔）
 */
#include <stdio.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <dlfcn.h>
#include <errno.h>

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
    if (argc < 2) {
        fprintf(stderr, "usage: ir_emit <freq> <on1> <off1> ... | ir_emit <freq> (stdin)\n");
        return 2;
    }
    int freq = atoi(argv[1]);

    void* h = dlopen("/vendor/lib64/hw/consumerir.lito.so", RTLD_NOW);
    if (!h) { printf("dlopen fail: %s\n", dlerror()); return 1; }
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
    if (argc > 2) {
        n = argc - 2;
        pat = malloc(n * sizeof(int32_t));
        for (int i = 0; i < n; i++) pat[i] = atoi(argv[i + 2]);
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
