#include <signal.h>
#include <execinfo.h>
#include <string.h>
#include <string>
#include "config/CemuConfig.h"
#include "util/helpers/StringHelpers.h"
#include "ExceptionHandler.h"

#include "Cafe/HW/Espresso/Debugger/GDBStub.h"
#include "Cafe/HW/Espresso/Debugger/GDBBreakpoints.h"

#if BOOST_OS_LINUX
#include "ELFSymbolTable.h"
#endif

#if BOOST_PLAT_ANDROID
#include <boost/stacktrace.hpp>
#endif

#if BOOST_PLAT_ANDROID && defined(__aarch64__)
#include <ucontext.h>
#include "Cafe/HW/Espresso/Recompiler/PPCRecompiler.h"

static void CrashLog_WriteHostState(siginfo_t* info, void* context)
{
	const mcontext_t& mc = ((ucontext_t*)context)->uc_mcontext;
	CrashLog_WriteLine(fmt::format("code {} fault address 0x{:x}", info->si_code, (uintptr_t)info->si_addr));
	CrashLog_WriteLine(fmt::format("pc 0x{:x} sp 0x{:x} memory_base 0x{:x}", (uint64)mc.pc, (uint64)mc.sp, (uintptr_t)memory_base));
	for (sint32 i = 0; i < 31; i++)
		CrashLog_WriteLine(fmt::format("x{}={:016x}{}", i, (uint64)mc.regs[i], (i % 4) == 3 ? "" : " "), (i % 4) == 3 || i == 30);

	PPCRecFunction_t* func = PPCRecompiler_findFunctionByHostAddress((uintptr_t)mc.pc);
	if (!func)
	{
		CrashLog_WriteLine("pc is not inside recompiled code");
		return;
	}
	const uintptr_t codeStart = (uintptr_t)func->x86Code;
	const uintptr_t codeEnd = codeStart + func->x86Size;
	CrashLog_WriteLine(fmt::format("pc is inside recompiled function {:08x} (size 0x{:x}) at host offset 0x{:x} of 0x{:x}", func->ppcAddress, func->ppcSize, (uintptr_t)mc.pc - codeStart, func->x86Size));
	CrashLog_WriteLine("host code:");
	for (sint32 i = -32; i < 16; i++)
	{
		const uintptr_t addr = (uintptr_t)mc.pc + (sint64)i * 4;
		if (addr < codeStart || addr + 4 > codeEnd)
			continue;
		CrashLog_WriteLine(fmt::format("{}{:08x}", i == 0 ? ">" : " ", *(uint32*)addr), false);
	}
	CrashLog_WriteLine("");
	CrashLog_WriteLine("guest code:");
	for (auto& range : func->list_ranges)
	{
		CrashLog_WriteLine(fmt::format("[{:08x}]", range.ppcAddress), false);
		const uint32 size = std::min<uint32>(range.ppcSize, 0x1000);
		for (uint32 i = 0; i < size && memory_isAddressRangeAccessible(range.ppcAddress + i, 4); i += 4)
			CrashLog_WriteLine(fmt::format(" {:08x}", memory_readU32(range.ppcAddress + i)), false);
		CrashLog_WriteLine("");
	}
}
#endif

#if BOOST_OS_LINUX && !BOOST_PLAT_ANDROID
void DemangleAndPrintBacktrace(char** backtrace, size_t size)
{
	ELFSymbolTable symTable;
	for (char** i = backtrace; i < backtrace + size; i++)
	{
		std::string_view traceLine{*i};

		// basic check to see if the backtrace line matches expected format
		size_t parenthesesOpen = traceLine.find_last_of('(');
		size_t parenthesesClose = traceLine.find_last_of(')');
		size_t offsetPlus = traceLine.find_last_of('+');
		if (!parenthesesOpen || !parenthesesClose || !offsetPlus ||
			 offsetPlus < parenthesesOpen || offsetPlus > parenthesesClose)
		{
			// fall back to default string
            CrashLog_WriteLine(traceLine);
			continue;
		}

		// attempt to resolve symbol from regular symbol table if missing from dynamic symbol table
		uint64 newOffset = -1;
		std::string_view symbolName = traceLine.substr(parenthesesOpen+1, offsetPlus-parenthesesOpen-1);
		if (symbolName.empty())
		{
			uint64 symbolOffset = StringHelpers::ToInt64(traceLine.substr(offsetPlus+1,offsetPlus+1-parenthesesClose-1));
			symbolName = symTable.OffsetToSymbol(symbolOffset, newOffset);
		}

        CrashLog_WriteLine(traceLine.substr(0, parenthesesOpen+1), false);

        CrashLog_WriteLine(boost::core::demangle(symbolName.empty() ? "" : symbolName.data()), false);

		// print relative or existing symbol offset.
        CrashLog_WriteLine("+", false);
		if (newOffset != -1)
		{
            CrashLog_WriteLine(fmt::format("0x{:x}", newOffset), false);
            CrashLog_WriteLine(traceLine.substr(parenthesesClose));
		}
		else
		{
            CrashLog_WriteLine(traceLine.substr(offsetPlus+1));
		}
	}
}
#endif

// handle signals that would dump core, print stacktrace and then dump depending on config
void handlerDumpingSignal(int sig, siginfo_t *info, void *context)
{
#if defined(ARCH_X86_64) && BOOST_OS_LINUX
	// Check for hardware breakpoints
	if (info->si_signo == SIGTRAP && info->si_code == TRAP_HWBKPT)
	{
		uint64 dr6 = _ReadDR6();
		g_gdbstub->HandleAccessException(dr6);
		return;
	}
#endif

    if(!CrashLog_Create())
        return; // give up if crashlog was already created

    char* sigName = strsignal(sig);
	if (sigName)
	{
		printf("%s!\n", sigName);
	}
	else
	{
		// should never be the case
		printf("Unknown core dumping signal!\n");
	}
    CrashLog_WriteLine(fmt::format("Error: signal {}:", sig));
#if BOOST_PLAT_ANDROID
#if defined(__aarch64__)
    CrashLog_WriteHostState(info, context);
#endif
    CrashLog_WriteLine(to_string(boost::stacktrace::stacktrace()));
#else
	void* backtraceArray[128];
	size_t size;

	// get void*'s for all entries on the stack
	size = backtrace(backtraceArray, 128);
    // replace the deepest entry with the actual crash address
#if defined(ARCH_X86_64) && BOOST_OS_LINUX > 0
    ucontext_t *uc = (ucontext_t *)context;
    backtraceArray[0] = (void *)uc->uc_mcontext.gregs[REG_RIP];
#endif

#if BOOST_OS_LINUX
	char** symbol_trace = backtrace_symbols(backtraceArray, size);

	if (symbol_trace)
	{
        DemangleAndPrintBacktrace(symbol_trace, size);
		free(symbol_trace);
	}
	else
	{
        CrashLog_WriteLine("Failed to read backtrace");
	}
#else
	backtrace_symbols_fd(backtraceArray, size, STDERR_FILENO);
#endif
#endif

    std::cerr << fmt::format("\nStacktrace and additional info written to:") << std::endl;
    std::cerr << cemuLog_GetLogFilePath().generic_string() << std::endl;

    CrashLog_SetOutputChannels(false, true);
    ExceptionHandler_LogGeneralInfo();
    CrashLog_SetOutputChannels(true, true);

	if (GetConfig().crash_dump == CrashDump::Enabled)
	{
		// reset signal handler to default and re-raise signal to dump core
		signal(sig, SIG_DFL);
		raise(sig);
		return;
	}
	cemuLog_waitForFlush();
	// exit process ignoring all issues
	_Exit(1);
}

void handler_SIGINT(int sig)
{
	/*
	 * Received when pressing CTRL + C in a console
	 * Ideally should be exiting cleanly after saving settings but currently
	 * there's no clean exit pathway (at least on linux) and exiting the app
	 * by any mean ends up with a SIGABRT from the standard library destroying
	 * threads.
	 */
	_Exit(0);
}

void ExceptionHandler_Init()
{
	struct sigaction action;
	action.sa_flags = 0;
	sigfillset(&action.sa_mask); // don't allow signals to be interrupted

	action.sa_handler = handler_SIGINT;
	sigaction(SIGINT, &action, nullptr);
	sigaction(SIGTERM, &action, nullptr);

    action.sa_flags = SA_SIGINFO;
    action.sa_handler = nullptr;
	action.sa_sigaction = handlerDumpingSignal;
	sigaction(SIGABRT, &action, nullptr);
	sigaction(SIGBUS, &action, nullptr);
	sigaction(SIGFPE, &action, nullptr);
	sigaction(SIGILL, &action, nullptr);
	sigaction(SIGIOT, &action, nullptr);
	sigaction(SIGQUIT, &action, nullptr);
	sigaction(SIGSEGV, &action, nullptr);
	sigaction(SIGSYS, &action, nullptr);
	sigaction(SIGTRAP, &action, nullptr);
}
