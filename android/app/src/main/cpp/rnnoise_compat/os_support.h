/* Stand-in for the os_support.h that RNNoise 0.2's vec.h and vec_neon.h include but the 0.2
 * release does not ship. It defines the same macros as upstream commit 372f7b4b ("Fix compilation
 * errors"), which later replaced this include with common.h. */
#ifndef HOPLINE_RNNOISE_OS_SUPPORT_H
#define HOPLINE_RNNOISE_OS_SUPPORT_H

#include <string.h>

#define OPUS_CLEAR(dst, n) (memset((dst), 0, (n) * sizeof(*(dst))))

#if !defined(OPUS_GNUC_PREREQ)
#if defined(__GNUC__) && defined(__GNUC_MINOR__)
#define OPUS_GNUC_PREREQ(_maj, _min) ((__GNUC__ << 16) + __GNUC_MINOR__ >= ((_maj) << 16) + (_min))
#else
#define OPUS_GNUC_PREREQ(_maj, _min) 0
#endif
#endif

#endif
