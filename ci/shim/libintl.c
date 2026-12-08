/* libintl.c — gettext 系列恒等实现（无翻译，直接返回原文） */
#include "libintl.h"

char *gettext(const char *msgid) { return (char *) msgid; }
char *dgettext(const char *domainname, const char *msgid) { (void) domainname; return (char *) msgid; }
char *dcgettext(const char *domainname, const char *msgid, int category) { (void) domainname; (void) category; return (char *) msgid; }
char *ngettext(const char *msgid1, const char *msgid2, unsigned long int n) { (void) n; return (char *) (n == 1 ? msgid1 : msgid2); }
char *dngettext(const char *domainname, const char *msgid1, const char *msgid2, unsigned long int n) { (void) domainname; return (char *) (n == 1 ? msgid1 : msgid2); }
char *bindtextdomain(const char *domainname, const char *dirname) { (void) domainname; return (char *) dirname; }
char *bind_textdomain_codeset(const char *domainname, const char *codeset) { (void) domainname; return (char *) codeset; }
char *textdomain(const char *domainname) { return (char *) domainname; }
