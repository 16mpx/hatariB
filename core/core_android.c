// Extra exports for the "ST Pocket" Android frontend (not part of upstream hatariB).
#include "../libretro/libretro.h"
#include "core.h"
#include "core_internal.h"
#include "../hatari/src/includes/main.h"
#include "../hatari/src/includes/configuration.h"

extern int Statusbar_CoreLeds(void); // statusbar.c
extern int Reset_Warm(void); // reset.c
extern int core_reset_colder(void); // core.c
extern int core_disk_android_drive(int d);       // core_disk.c: d>=0 selects drive, returns current
extern int core_disk_android_inserted(int d);    // core_disk.c: image index in drive d, or -1

RETRO_API int hatarib_ext_leds(void) { return Statusbar_CoreLeds(); }
RETRO_API int hatarib_ext_drive(int d) { return core_disk_android_drive(d); }
RETRO_API int hatarib_ext_inserted(int d) { return core_disk_android_inserted(d); }
RETRO_API void hatarib_ext_reset(int cold) { if (cold) core_reset_colder(); else Reset_Warm(); }
RETRO_API int hatarib_ext_cpu_mhz(void) { return ConfigureParams.System.nCpuFreq; }
RETRO_API void hatarib_ext_cycle_cpu(void) { config_cycle_cpu_speed(); }

// File dates for hard disk folders, which the libretro file interface does not carry.
RETRO_API void hatarib_ext_file_dates(int64_t (*get)(const char*), int (*set)(const char*, int64_t))
{
	core_ext_mtime = get;
	core_ext_set_mtime = set;
}
