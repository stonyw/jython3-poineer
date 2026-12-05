# _socket: the native socket layer that socket.py builds on.
#
# The types and the module functions are written here in Python because socket.py subclasses
# `_socket.socket` and declares its own `__slots__`; a base class with a `__dict__` would refuse
# that. Everything that has to touch a file descriptor is an injected `_jy3_*` function, which the
# Java side implements on java.nio.channels. This module deliberately has no `__all__`: the
# reference has none either, and socket.py copies its public names with `os._get_exports_list`,
# which filters the ones starting with an underscore.
#
# errno values and messages are the macOS ones, which is what this runtime is measured against.

import sys

AF_UNSPEC = 0
AF_UNIX = 1
AF_INET = 2
AF_INET6 = 30

SOCK_STREAM = 1
SOCK_DGRAM = 2
SOCK_RAW = 3
SOCK_RDM = 4
SOCK_SEQPACKET = 5

SOL_SOCKET = 65535

SO_DEBUG = 1
SO_ACCEPTCONN = 2
SO_REUSEADDR = 4
SO_KEEPALIVE = 8
SO_DONTROUTE = 16
SO_BROADCAST = 32
SO_USELOOPBACK = 64
SO_LINGER = 128
SO_OOBINLINE = 256
SO_REUSEPORT = 512
SO_SNDBUF = 4097
SO_RCVBUF = 4098
SO_SNDLOWAT = 4099
SO_RCVLOWAT = 4100
SO_SNDTIMEO = 4101
SO_RCVTIMEO = 4102
SO_ERROR = 4103
SO_TYPE = 4104

SHUT_RD = 0
SHUT_WR = 1
SHUT_RDWR = 2

MSG_OOB = 1
MSG_PEEK = 2
MSG_DONTROUTE = 4
MSG_EOR = 8
MSG_TRUNC = 16
MSG_CTRUNC = 32
MSG_WAITALL = 64
MSG_DONTWAIT = 128
MSG_EOF = 256

IPPROTO_IP = 0
IPPROTO_TCP = 6
IPPROTO_UDP = 17
IPPROTO_IPV6 = 41

SOL_IP = 0
SOL_TCP = 6
SOL_UDP = 17

IPV6_UNICAST_HOPS = 4
IPV6_MULTICAST_IF = 9
IPV6_MULTICAST_HOPS = 10
IPV6_MULTICAST_LOOP = 11
IPV6_JOIN_GROUP = 12
IPV6_LEAVE_GROUP = 13
IPV6_CHECKSUM = 26
IPV6_V6ONLY = 27
IPV6_RECVTCLASS = 35
IPV6_TCLASS = 36
IPV6_RECVHOPLIMIT = 37
IPV6_RECVRTHDR = 38
IPV6_RECVHOPOPTS = 39
IPV6_RECVDSTOPTS = 40
IPV6_USE_MIN_MTU = 42
IPV6_RECVPATHMTU = 43
IPV6_PATHMTU = 44
IPV6_PKTINFO = 46
IPV6_HOPLIMIT = 47
IPV6_NEXTHOP = 48
IPV6_HOPOPTS = 49
IPV6_DSTOPTS = 50
IPV6_RTHDR = 51
IPV6_RTHDRDSTOPTS = 57
IPV6_RECVPKTINFO = 61
IPV6_DONTFRAG = 62
IPV6_RTHDR_TYPE_0 = 0

TCP_NODELAY = 1
TCP_MAXSEG = 2
TCP_KEEPALIVE = 16
TCP_KEEPINTVL = 257
TCP_KEEPCNT = 258

AI_PASSIVE = 1
AI_CANONNAME = 2
AI_NUMERICHOST = 4
AI_ALL = 256
AI_ADDRCONFIG = 1024
AI_V4MAPPED = 2048
AI_NUMERICSERV = 4096
AI_DEFAULT = 3072

NI_NOFQDN = 1
NI_NUMERICHOST = 2
NI_NAMEREQD = 4
NI_NUMERICSERV = 8
NI_DGRAM = 16
NI_MAXHOST = 1025
NI_MAXSERV = 32

INADDR_ANY = 0
INADDR_BROADCAST = 0xFFFFFFFF
INADDR_LOOPBACK = 0x7F000001
INADDR_NONE = 0xFFFFFFFF

IPPORT_RESERVED = 1024
SOMAXCONN = 128

has_ipv6 = True


class socket:
    """A socket, described by a file descriptor this runtime hands out."""

    __slots__ = ("_fd", "_family", "_type", "_proto", "_timeout", "_finalizer")

    def __init__(self, family=-1, type=-1, proto=-1, fileno=None):
        if fileno is None:
            if family == -1:
                family = AF_INET
            if type == -1:
                type = SOCK_STREAM
            if proto == -1:
                proto = 0
            fd = _jy3_new(family, type, proto)
        else:
            fd = _jy3_index(fileno)
            family, type, proto = _jy3_info(fd, family, type, proto)
        self._fd = fd
        self._family = family
        self._type = type
        self._proto = proto
        # The event goes out with the fields `repr` needs already set, as the reference's `self` has
        # its family, type and protocol by the time a hook can look at it.
        sys.audit("socket.__new__", self, family, type, proto)
        self._timeout = getdefaulttimeout()
        # CPython's sock_dealloc closes the descriptor when the last reference goes. A JVM has no
        # such moment, so the Java side guards this wrapper and closes the descriptor when the
        # wrapper is collected; close() and detach() cancel the guard before they hand the
        # descriptor away. See Finalization in org.python.core.
        previous = getattr(self, "_finalizer", None)
        if previous is not None:
            _jy3_cancel_finalize(previous)
        self._finalizer = _jy3_finalize(self, fd)

    @property
    def family(self):
        return self._family

    @property
    def type(self):
        return self._type

    @property
    def proto(self):
        return self._proto

    def __repr__(self):
        return "<socket object, fd=%d, family=%d, type=%d, proto=%d>" % (
            self.fileno(), self.family, self.type, self.proto)

    def fileno(self):
        return self._fd

    def close(self):
        fd = self._fd
        if fd >= 0:
            self._fd = -1
            finalizer = getattr(self, "_finalizer", None)
            self._finalizer = None
            if finalizer is not None:
                _jy3_cancel_finalize(finalizer)
            _jy3_close(fd)

    def detach(self):
        fd = self._fd
        if fd < 0:
            raise OSError(9, "Bad file descriptor")
        self._fd = -1
        finalizer = getattr(self, "_finalizer", None)
        self._finalizer = None
        if finalizer is not None:
            _jy3_cancel_finalize(finalizer)
        return fd

    def bind(self, address):
        sys.audit("socket.bind", self, address)
        _jy3_bind(self._fd, address)

    def listen(self, backlog=None):
        if backlog is None:
            backlog = SOMAXCONN
        _jy3_listen(self._fd, backlog)

    def _accept(self):
        return _jy3_accept(self._fd, self._timeout)

    def connect(self, address):
        _jy3_connect(self._fd, address, self._timeout)

    def connect_ex(self, address):
        return _jy3_connect_ex(self._fd, address, self._timeout)

    def send(self, data, flags=0):
        return _jy3_send(self._fd, data, flags, self._timeout)

    def sendall(self, data, flags=0):
        _jy3_sendall(self._fd, data, flags, self._timeout)

    def sendto(self, data, *args):
        if len(args) == 1:
            flags = 0
            address = args[0]
        elif len(args) == 2:
            flags, address = args
        else:
            raise TypeError(
                "sendto() takes 2 or 3 arguments (%d given)" % (len(args) + 1))
        return _jy3_sendto(self._fd, data, flags, address, self._timeout)

    def recv(self, bufsize, flags=0):
        return _jy3_recv(self._fd, bufsize, flags, self._timeout)

    def recv_into(self, buffer, nbytes=0, flags=0):
        return _jy3_recv_into(self._fd, buffer, nbytes, flags, self._timeout)

    def recvfrom(self, bufsize, flags=0):
        return _jy3_recvfrom(self._fd, bufsize, flags, self._timeout)

    def recvfrom_into(self, buffer, nbytes=0, flags=0):
        return _jy3_recvfrom_into(self._fd, buffer, nbytes, flags, self._timeout)

    def shutdown(self, how):
        _jy3_shutdown(self._fd, how)

    def getsockname(self):
        return _jy3_getsockname(self._fd)

    def getpeername(self):
        return _jy3_getpeername(self._fd)

    def getsockopt(self, level, optname, buflen=None):
        return _jy3_getsockopt(self._fd, level, optname, buflen)

    def setsockopt(self, level, optname, value, optlen=None):
        _jy3_setsockopt(self._fd, level, optname, value)

    def gettimeout(self):
        return self._timeout

    # `_socket.socket.timeout` is the read-only member the C type exposes; programs read it where
    # they would otherwise call `gettimeout()` (imaplib's tests compare it to None).
    @property
    def timeout(self):
        return self._timeout

    def settimeout(self, value):
        if value is None:
            self._timeout = None
            return
        value = _jy3_as_double(value)
        if value < 0:
            raise ValueError("Timeout value out of range")
        self._timeout = value

    def setblocking(self, flag):
        self._timeout = 0.0 if not flag else None

    def getblocking(self):
        return self._timeout != 0.0


SocketType = socket


def socketpair(family=None, type=SOCK_STREAM, proto=0):
    if family is None:
        family = AF_UNIX
    a, b = _jy3_pair(family, type, proto)
    return (socket(family, type, proto, a), socket(family, type, proto, b))


def close(fd):
    _jy3_close(fd)


def dup(fd):
    return _jy3_dup(fd)


def gethostname():
    return _jy3_gethostname()


def gethostbyname(hostname):
    return _jy3_gethostbyname(hostname)


def gethostbyname_ex(hostname):
    return _jy3_gethostbyname_ex(hostname)


def gethostbyaddr(ip_address):
    return _jy3_gethostbyaddr(ip_address)


def getaddrinfo(host, port, family=0, type=0, proto=0, flags=0):
    return _jy3_getaddrinfo(host, port, family, type, proto, flags)


def getservbyname(servicename, protocolname=""):
    return _jy3_getservbyname(servicename, protocolname)


def getservbyport(port, protocolname=""):
    return _jy3_getservbyport(port, protocolname)


def getnameinfo(sockaddr, flags):
    return _jy3_getnameinfo(sockaddr, flags)


def inet_aton(ip_address):
    return _jy3_inet_aton(ip_address)


def inet_ntoa(packed_ip):
    return _jy3_inet_ntoa(packed_ip)


def inet_pton(address_family, ip_string):
    return _jy3_inet_pton(address_family, ip_string)


def inet_ntop(address_family, packed_ip):
    return _jy3_inet_ntop(address_family, packed_ip)


def htons(x):
    return _jy3_htons(x)


def htonl(x):
    return _jy3_htonl(x)


def ntohs(x):
    return _jy3_ntohs(x)


def ntohl(x):
    return _jy3_ntohl(x)


_default_timeout = None


def getdefaulttimeout():
    return _default_timeout


def setdefaulttimeout(timeout):
    global _default_timeout
    if timeout is None:
        _default_timeout = None
        return
    timeout = _jy3_as_double(timeout)
    if timeout < 0:
        raise ValueError("Timeout value out of range")
    _default_timeout = timeout
