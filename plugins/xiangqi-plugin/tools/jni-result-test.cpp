#include "pikafish_result.h"
#include <cstdlib>
#include <iostream>
#include <vector>
int main(int argc, char** argv) {
    using PikafishBridge::formatAnalysisResult;
    const std::string pause = "info string thermal-paused: cooling required";
    int checks = 0;
    auto check = [&](bool pass) { if (!pass) std::exit(1); ++checks; };
    check(formatAnalysisResult({pause, "bestmove 0000"}) == pause + "\nbestmove 0000");
    check(formatAnalysisResult({"info depth 10 score cp 24 pv h2e2 h7e7", pause, "bestmove h2e2"})
          == pause + "\nbestmove 0000");
    check(formatAnalysisResult({pause, "info depth 10 pv h2e2", "bestmove 0000"})
          == pause + "\nbestmove 0000");
    check(formatAnalysisResult({"info depth 10 score cp 24 pv h2e2 h7e7", "bestmove h2e2"})
          == "info depth 10 score cp 24 pv h2e2 h7e7\nbestmove h2e2");
    check(formatAnalysisResult({"info depth 1", "readyok", "bestmove h2e2"}) == "bestmove h2e2");
    check(formatAnalysisResult({"bestmove 0000"}) == "bestmove 0000");
    const std::string terminal="info string xq-terminal draw reason engine-rule";
    check(formatAnalysisResult({"info depth 10 pv h2e2",terminal,"bestmove h2e2"})==terminal+"\nbestmove 0000");
    check(formatAnalysisResult({"info string xq-style aggressive selected 1 budgetcp 12","bestmove h2e2"})
          =="info string xq-style aggressive selected 1 budgetcp 12\nbestmove h2e2");
    std::vector<std::string> large(500, "info depth 10 pv h2e2 h7e7");
    large.push_back(pause); large.push_back("bestmove 0000");
    check(formatAnalysisResult(large) == pause + "\nbestmove 0000");
    if (argc > 1 && std::string(argv[1]) == "--format-stdin") {
        std::vector<std::string> lines; std::string line;
        while (std::getline(std::cin, line)) lines.push_back(line);
        std::cout << formatAnalysisResult(lines);
    } else std::cout << "PASS " << checks << " JNI formatter checks\n";
}
