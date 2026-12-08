/* libintl.h — proxy-libintl 式垫片（bionic 无 gettext 头文件）
 * 声明与 GNU gettext 兼容；实现见 libintl.c（全部恒等返回，无翻译）。 */
#ifndef _LIBINTL_SHIM_H
#define _LIBINTL_SHIM_H

char *gettext(const char *msgid);
char *dgettext(const char *domainname, const char *msgid);
char *dcgettext(const char *domainname, const char *msgid, int category);
char *ngettext(const char *msgid1, const char *msgid2, unsigned long int n);
char *dngettext(const char *domainname, const char *msgid1, const char *msgid2,
                unsigned long int n);
char *bindtextdomain(const char *domainname, const char *dirname);
char *bind_textdomain_codeset(const char *domainname, const char *codeset);
char *textdomain(const char *domainname);

#endif /* _LIBINTL_SHIM_H */
