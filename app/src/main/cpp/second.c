/* A second instance with private working memory. The pronunciation code is
 * reentrant. Only the inactive instance can be used by the update worker. */
#define kt_say second_say
#define kt_ids second_ids
#define kt_init second_init
#define kt_load second_load
#include "engine/kt.c"
