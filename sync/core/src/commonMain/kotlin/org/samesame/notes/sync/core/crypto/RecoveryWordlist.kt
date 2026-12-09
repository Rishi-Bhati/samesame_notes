package org.samesame.notes.sync.core.crypto

/**
 * Fixed 2048-word lowercase English wordlist for 24-word vault key recovery codes (11 bits per word).
 * Word order is part of the recovery-code format and must never be reordered once shipped.
 */
internal object RecoveryWordlist {
    private const val RAW_WORDS: String = """
        able abort about above absolute accept accepted accepts access accessed account acct acpid acquire acquired active
        actual actually adaptive added adding adds adjust adjusted affected after again against alias aliased aliases aliasing
        align alive allow allowed allowing allows alone along alpha alphabet already alsa also altchars alter although
        altsep always among amount analysis anchor anchors android angle annotate another answer anything anyway anywhere appear
        appears append appended applied applies apply approach apps arch archive archives archs arcname area areas aren
        ares argparse argument around array arrow asked assert assign assigned assume assumed assumes assuming async atexit
        atomic attached attempt attempts audit auditd aureport ausearch auth author auto autoconf autogen automake avail avatars
        average avoid await aware away back backend backends backup backups backward badge band banner base based
        basename bases bash basic basis batch because become becomes been before begin begins behaves being believe
        below best besti bestj bestsize beta better between bgcolor bias bigger binaries binary bind binding bindings
        bits black blank blob block blocking blocks blog blue body bold boot border borders both bottom
        bound boundary bounded bounds boxes bplist branch break breaking breaks brew broken browse browsed browser browsers
        btop bugs build building builds built builtin builtins button byte bytecode bytes cache cached caches caching
        cafile call callable callback called caller callers calling calls cannot canonic canvas capture care careful caret
        cargo case cases catalog catch category caught cause caused causes cava ceiling cell center cert certain
        cfile chain change changed changes changing channel channels char charjunk chars charset check checked checker checkers
        checking checks child children chmod choice choices chown chunk chunks circle circular clamp clang clash class
        classes classic clean cleanup clear cleared click client clients clock clone cluster cmake cmdline cmdloop cmdqueue
        code codec codecov codecs codes coding coeff coerce collect colno colon color colorize colors column columns
        colwidth combined combo come comes comma command commands comment comments commit commits common commonly comp compact
        compare compared compile compiled compiler compiles complete complex compound compress comps comptype compute computed concrete cond
        conf config conflict conn connect consider consists console const constant consume consumed contact contain contains content
        contents context continue control controls conv convert converts cookie copied copies copy copying copyreg cord core
        corner coro correct could couldn count counted counter counts course cover coverage covered crates create created
        creates creating critical ctypes cups curframe current cursect custom cutoff cycle cycles cyrillic daemon dark darwin
        data database date dates datetime daylight days dead deal debug debugged debugger decide decimal decode decoded
        decoder decoding dedent deep deepcopy default defaults define defined defines defining degrees delay delete deleted delim
        delimit delims delta density deop depend depends depth deque derived desc describe design designed desired desktop
        dest detach detail detailed details detect detected devel device devices devnull dialect didn diff differ digest
        digit digits disable disabled discard disk disks dispatch display dist distance divide divmod docloc docs doctest
        document does doesn doing domain done dotplace dotted double down download doxygen drawing drawn drive driver
        drivers drop dummy dump dumps dynamic each earlier early easier easily easy echo edge edit edited
        editing editor effect effort either elem element elements elfutils elif ellipsis else elts email embed embedded
        emit empty emulator enable enabled enables encode encoded encoder encoding endian ending endings ends endswith endtime
        engine enough ensure ensures enter entered entire entities entries entry epilog epoch epoll equal errmsg error
        errors errwrite escape escaped escapes etype even event eventfun events ever every exact exactly example examples
        exceeds excel except exclude exec execute executed exist existing exists exit exits expand expanded expat expect
        expected expects explicit exponent export exported exports expr extend extended extent external extra extract extras extsep
        facility fact factory fail failed fails failure failures fall fallback false family fast faster fdel feature
        features fetch ffat ffile ffuf fget field fields figure figures file filemode fileobj fileout files fill
        filled filling filter filtered filters final finalize finally find finder finding finds fine finished first fixed
        fixes flag flaglist flags flat flavor flex float floating floats floor flow flto flush fname fnmatch
        focus fold folder folders follow followed follows font fonts force forced fork form format formats former
        forms forward found four fpname fqname fracpart fragment frame framer frames free freebsd from fromlist fromutc
        front frozen full fullname fully further fuse future fuzz fuzzing game garbage gctest general generate generic
        getcwd getdoc getline getlines getopt getreply gets getstate getter gettext getting github give given gives giving
        glibc glob global globalns globals globs gmail gmake gmtoff gname goal goes going good google goto
        governor gradlew granted graph graphics graphs greater green grep grid group grouping groups guess guide half
        hand handle handled handler handlers handles handling happen happens hard hardware hash hashlib have haven having
        head header headers heading heap heappop height held hello help helper helpers helpful hence here hereby
        hextets hidden hide high higher highest highly history hits hold holds home homecls hook hope hour
        hours however hpijs href huge human iana ibireme icon icons idea ident identify idle ietf ignore
        ignored ignoring illegal image images imap import imported importer imports improve inch include included includes increase
        indent indented indents index indicate indices inexact infile info inherit inline inner inplace input inputs insert
        inserted inside inspect inst install installs instance instead invcdf invoke invoked isabs isatty isclass isdigit isfile
        isjunk islink ismethod ismodule ispkg isspace issue issued issues issym item items itself jack java jobs
        join jpeg julian jump junk just kdab keep keepends keeping keeps kept kernel keyboard keyed keys
        keyword keywords kill kind kinds klass know known kwarg label labels lambda lang language large larger
        largest last lastcmd lasti later latest latin latter launch layer layout ldap lead leading leaf leak
        leap learn least leave leaving left leftover legacy legal less letter level levels lexer lexists libc
        libexpat libnet libpcap library libs libtool liburcu libuv license licensed licenses like likely limit limited limits
        line linear linejunk lineno lines linesep lineterm link linkage linked linker linking linkname links linux list
        listed listen listinfo listing lists little live load loaded loader loads local locale locales locally localns
        locals located lock locked logb logger logging logic logical login logo logs long longer longest longopts
        look looking looks lookup loop loopback lots lower lowest lstat machine machines macro made magic mail
        mailbox mailing mailman mailto main major make makefile makes making malloc manage manager managers manual manually
        many mapped mapping mappings maps march margin margins mark marked marker markers marks markup mask master
        match matched matches matching math matrix matter maxc maximum maxsize maybe mean meaning means meant media
        median member members memo memoize memory menu menus merge meson message messages meth method methods middle
        might mimalloc mime minimal minimum minor minus minute minutes misses missing mixed mixin mmap mode model
        modern modes modified modifier modify modname modpkgs module modules modulo moment monetary monitor month months more
        mount mounted mouse move moved moves moving msgout mtime mtools mtune much multi multiple multiply music
        musl must mutable mutex myoff name named names native nbits nbytes ncspot ndiff ndigits near nearest
        nearly need needed needs negative neither nested nesting netmask netrc network networks never newcls newer newfile
        newitem newline newlines newly news next nextchar nextfile nexttok ngettext nightly ninja node nodes none nonlocal
        nonzero noqa normal normally normcase note notes nothing notice notify null objc object objects objid obtain
        obtained obtype occur occurred occurs octet octets offers official often older omit omitted once onclick onerror
        ones onexc online only onto opcode opcodes open opened opener openhook opening opens openssl openttd operand
        operands operator opmap opname optimize optname opts order ordering orelse oriented origin original other others otoff
        outcome outline output outputs outside over overflow overhead overload override overview owned owner pack package packages
        packed packet padded padding page pager pages pair pairs paper parallel param params parent parents parse
        parsed parser parsers parsing part partial parties parts party pass passed passes passing passwd password past
        patch patches patent pattern patterns payload pcre pcregrep pcretest peek pencolor pending pendown pensize people percent
        perform perhaps perl phcount phone photo pick pickle pickled pickler pickling picture pictures piece pieces pipe
        pipesize pkgconf place placed places plain platform play playback player please plist plugin plugins plural plus
        pname policy poll poly polygon popen popped popular popup port portable porting ports power ppdentry pprof
        practice prec prefer prefix prefixes prepare prepend presence present preset pretty prev prevent prevents preview private
        probably problem problems prod produce produced produces product profile profiler prog progname program programs progress project
        projects prompt proper properly property proto protocol provide provided provides proxy pstats pthread pthreads ptype public
        pull pulse pure push pushed putcmd pxlcolor pydantic pylist python quality qualname quantize queries query queue
        queues quick quiet quit quite quitting quot quota quote quoted quotes quotient quoting race raise raised
        raiseit raises random range ranges rate rather rawdata reached read readable reader reading readline readlink readonly
        reads ready real really realname reason reasons rebuild receive received recent recently record records recv reduce
        reduces reductor refer register regular related relative release released releases relevant reliable relies relocs relro remain
        remains remote remove removed removes rename rendered renderer repeat repeated replace replaced replaces reply repo repology
        report reported reports request requests require required requires reserved reset resolve resolved resource resp respect response
        rest restart restore result results resume retained return returned returns reverse reversed rfind right rights ripgrep
        risk root roots rotate rotdig round rounded rounding routine routines rows ruby rubygems rule rules runctx
        runner running runs runtime rust rustfmt safe safety same sample samples satisfy save saved saves saving
        says sbin scale scan scanning schema scheme scope screen script scripts sdocx search searched searches second
        seconds secret sectname seed seek seekable seeking seems seen segment segments select selected selector self semantic
        semver send sendall sendcmd sendfile sending sense sent sentinel separate seps sequence serial series server servers
        service services sets setstate setter setting settings settrace setup several shell shields shift shlex short should
        shouldn show showing shown shows shutdown shutil side sigma sign signal signals signed signing similar since
        single site size sizes skip skipped skipping skips slash slashes sleep slice slightly slope slot slots
        slow slower small smaller smallest snap snapshot software some someone somewhat soon sort sorted sorting sound
        source sources space spaces spam span sparse spec special specific specify specs speed split splitext spooler
        spoolers spot spotatui spotify square ssnote stable stack stamp standard star start started starting starts startup
        stat statd state states static statres stats status stay steghide step steps still stitem stoken stop
        stopped stops storage store stored stuff style subclass subject submit subnets subset subtract subtype success such
        sudo sudoers suffix suffixes suitable suite summary super supplied supply support supports suppress sure switch symbol
        symbolic symbols symlink symlinks sync syntax table tables tabs tabsize tags tail take taken takes taking
        tarballs tarfile target targets tarinfo task tasks tcmalloc team tell tells temp tempfile template term terminal
        terms terse test tested testing testmod tests text texts textwrap than thanks that their them theme
        themes themonth then there these they theyear thing things think third this though thread threads three
        through throw thus tilt time timeit timeout timer times timezone timing timings title today together token
        tokenize tokens tolines tolist tool tools topdown topfd topic topics total towards trace tracer traces tracing
        track tracker tracking trailing transfer traps traverse treat treated tree trick tried tries trigger triple triples
        true truncate trying ttype turn turned turns turtle twice type typed typename types typical typing tzinfo
        tzname ugrep unable uname unbound under undo unicode uniform unique unit units unittest unknown unless unlike
        unlink unlock unlocked unpack unpacked unseen unsigned untagged until unused unwrap update updated updates updating upon
        upper urcu usable usage used useful user userhome username users uses using usual usually util utility
        utils utime vamp vector vendor verify very video videolan view virtual visible visit visitor voidcmd wait
        waiting waitpid walk want wants warn warning warnings wavpack ways weakref website week weekday weeks weights
        welcome well were wfile what whatever wheel when whence whenever where whether which while white whole
        wide widget width widths wiki wildcard will window windows wish with within without word words work
        workers workflow working works world worst worth would wrap wrapped wrapper wrapping wraps writable write writes
        writing written wrong wrote xscale year years yield yielded yields your yscale zero zeropad zipfile zone
    """

    val words: List<String> = RAW_WORDS.trim().split(Regex("\\s+")).also {
        require(it.size == 2048) { "Recovery wordlist must contain 2048 words, got \${it.size}" }
    }

    val indexByWord: Map<String, Int> = words.withIndex().associate { (idx, word) -> word to idx }
}
